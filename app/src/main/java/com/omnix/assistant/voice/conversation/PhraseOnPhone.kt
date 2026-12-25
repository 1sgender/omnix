package com.omnix.assistant.voice.conversation

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.annotation.RequiresApi
import com.omnix.assistant.voice.live.PcmPipeFeeder
import com.omnix.assistant.voice.stt.RecognizerBeepMuter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlinx.coroutines.yield

/**
 * Одна готовая фраза, распознанная самим телефоном: запасной путь переводчика без интернета.
 *
 * Микрофон распознаватель не трогает: ему отдаётся уже записанная фраза. До 25.12 он слушал сам и
 * в тишине или на тихом звуке перезапускался без конца — каждый раз с бипом, а перевода не было.
 * Здесь он запускается один раз на фразу, и повторять ему нечего.
 */
class PhraseOnPhone(context: Context) {

    private val appContext = context.applicationContext
    private val oneAtATime = Mutex()

    /** Текст фразы; null — телефон так не умеет (до Android 13) или ничего не разобрал. */
    suspend fun transcribe(samples: ShortArray, sampleRate: Int, languageTag: String, muteMusic: Boolean): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return oneAtATime.withLock {
            withTimeoutOrNull(TIMEOUT_MS) { recognize(samples, sampleRate, languageTag, muteMusic) }
        }?.trim()?.takeIf { it.isNotEmpty() }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun recognize(samples: ShortArray, sampleRate: Int, tag: String, muteMusic: Boolean): String? = coroutineScope {
        val (read, write) = ParcelFileDescriptor.createPipe()
        val feeding = launch(Dispatchers.IO) { write.use { feed(it, PcmPipeFeeder.toBytes(samples)) } }
        try {
            withContext(Dispatchers.Main) { listen(intentFor(tag, read, sampleRate), muteMusic) }
        } finally {
            feeding.cancel()
            runCatching { read.close() }
        }
    }

    /** Запись не блокирует поток: распознаватель, который не читает, не подвесит переводчик. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun feed(pipe: ParcelFileDescriptor, bytes: ByteArray) {
        var sent = 0
        try {
            Os.fcntlInt(pipe.fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
            while (sent < bytes.size) {
                sent += writeSome(pipe, bytes, sent)
                yield()
            }
        } catch (e: ErrnoException) {
            // Распознаватель закрыл канал раньше — остаток фразы ему не нужен.
            Log.d(TAG, "pipe closed after $sent bytes: ${e.message}")
        }
    }

    private suspend fun writeSome(pipe: ParcelFileDescriptor, bytes: ByteArray, from: Int): Int = try {
        Os.write(pipe.fileDescriptor, bytes, from, bytes.size - from)
    } catch (e: ErrnoException) {
        if (e.errno != OsConstants.EAGAIN) throw e
        delay(PIPE_FULL_WAIT_MS)
        0
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun listen(intent: Intent, muteMusic: Boolean): String? {
        val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext) }.getOrNull() ?: return null
        val beep = RecognizerBeepMuter(appContext)
        try {
            return suspendCancellableCoroutine { cont ->
                recognizer.setRecognitionListener(OnePhrase { text -> if (cont.isActive) cont.resume(text) })
                beep.mute(includeMusic = muteMusic)
                recognizer.startListening(intent)
            }
        } finally {
            beep.unmuteAfter(RecognizerBeepMuter.AFTER_EVENT_MS)
            runCatching { recognizer.destroy() }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun intentFor(tag: String, audio: ParcelFileDescriptor, sampleRate: Int) =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, audio)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, sampleRate)
        }

    /** Ждёт итог фразы. После речи Google часто шлёт ошибку вместо итога — тогда годится последний текст. */
    private class OnePhrase(private val done: (String?) -> Unit) : RecognitionListener {
        private var latest: String? = null

        private fun textOf(bundle: Bundle?): String? =
            bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

        override fun onPartialResults(partialResults: Bundle?) {
            latest = textOf(partialResults) ?: latest
        }

        override fun onResults(results: Bundle?) = done(textOf(results) ?: latest)

        override fun onError(error: Int) {
            Log.i(TAG, "phrase ended with error $error")
            done(latest)
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private companion object {
        const val TAG = "PhraseOnPhone"
        const val TIMEOUT_MS = 10_000L
        const val PIPE_FULL_WAIT_MS = 5L
    }
}
