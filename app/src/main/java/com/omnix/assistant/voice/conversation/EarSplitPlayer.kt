package com.omnix.assistant.voice.conversation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Озвучивает перевод: владельцу — в наушник, собеседнику — из динамика телефона
 * ([speak] с phoneSpeaker). Синтез идёт в файл, звук играется в стерео
 * по обычному каналу (A2DP). Пока слушает микрофон наушника, наушник в режиме гарнитуры (SCO):
 * звук моно, в оба уха и как в звонке.
 */
class EarSplitPlayer(
    context: Context,
    /** Свой голос для языков без системного голоса (туркменский). */
    private val ownVoice: TranslatorOwnVoice
) {

    private val appContext = context.applicationContext
    private val ready = CompletableDeferred<Boolean>()
    private val tts: TextToSpeech = TextToSpeech(appContext) { status ->
        ready.complete(status == TextToSpeech.SUCCESS)
    }
    @Volatile
    private var track: AudioTrack? = null
    private val synthLock = Mutex()

    /** Есть ли голос для языка (туркменского у системных движков обычно нет). */
    suspend fun canSpeak(language: String): Boolean {
        if (!ready.await()) return false
        return tts.isLanguageAvailable(Locale.forLanguageTag(language)) >= TextToSpeech.LANG_AVAILABLE
    }

    /**
     * [ear] null — в оба канала (вслух на телефоне). false — голоса для языка
     * нет или синтез не удался: перевод только на экране.
     */
    suspend fun speak(text: String, language: String, ear: Ear?, phoneSpeaker: Boolean = false): Boolean {
        val prepared = prepare(text, language, ear) ?: return false
        return play(prepared, phoneSpeaker)
    }

    /** Готовый к проигрыванию перевод: стерео PCM 16 бит. */
    class Prepared(val stereo: ShortArray, val sampleRate: Int)

    /**
     * Синтезирует перевод заранее, пока звучит предыдущий. null — голоса для языка нет или синтез
     * не удался: перевод только на экране. [speed] 1.0 — обычный темп; больше — догоняем
     * собеседника, который говорит без пауз.
     */
    suspend fun prepare(text: String, language: String, ear: Ear?, speed: Float = 1f): Prepared? {
        if (text.isBlank()) return null
        // По одной фразе: у системного движка один слушатель на все фразы.
        val decoded = synthLock.withLock {
            // Свой голос OMNIX (голос диктора) — первым, как у ассистента; системный — если своего нет.
            (if (ownVoice.canSpeak(language)) ownVoice.synthesize(text, language, speed) else null)
                ?: if (canSpeak(language)) {
                    synthesize(text, Locale.forLanguageTag(language), speed)
                        // Битый заголовок WAV от движка синтеза — не повод ронять разговор.
                        ?.let { wav -> runCatching { PcmWav.decode(wav) }.getOrNull() }
                } else {
                    null
                }
        } ?: return null
        val mono = PcmWav.toMono(decoded.samples, decoded.channels)
        if (mono.isEmpty()) return null
        return Prepared(if (ear == null) PcmWav.toBothEars(mono) else PcmWav.toSingleEar(mono, ear), decoded.sampleRate)
    }

    /**
     * Играет до конца. false — аудиовыход отказал: перевод останется на экране. [asCall] — наушник
     * сейчас слушает своим микрофоном, и обычный звук в него не идёт, только звук звонка.
     */
    suspend fun play(prepared: Prepared, phoneSpeaker: Boolean, asCall: Boolean = false): Boolean = try {
        playPcm(prepared.stereo, prepared.sampleRate, phoneSpeaker, asCall)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "playback failed: ${e.javaClass.simpleName}")
        false
    }

    fun stop() {
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    fun release() {
        stop()
        runCatching { tts.shutdown() }
        ownVoice.release()
    }

    private suspend fun synthesize(text: String, locale: Locale, speed: Float): ByteArray? = withContext(Dispatchers.IO) {
        val file = File(appContext.cacheDir, "ear-${UUID.randomUUID()}.wav")
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Boolean>()
        try {
            synchronized(tts) {
                tts.setLanguage(locale)
                tts.setSpeechRate(speed.coerceIn(0.5f, 2f))
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == id) done.complete(true)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == id) done.complete(false)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId == id) done.complete(false)
                    }
                })
                if (tts.synthesizeToFile(text, Bundle(), file, id) != TextToSpeech.SUCCESS) return@withContext null
            }
            val ok = withTimeoutOrNull(SYNTH_TIMEOUT_MS) { done.await() } ?: false
            if (ok && file.length() > 44) file.readBytes() else null
        } catch (e: Exception) {
            Log.w(TAG, "synthesis failed: ${e.javaClass.simpleName}")
            null
        } finally {
            file.delete()
        }
    }

    private suspend fun playPcm(stereo: ShortArray, sampleRate: Int, phoneSpeaker: Boolean, asCall: Boolean) = withContext(Dispatchers.IO) {
        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (asCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(stereo.size * 2)
            .build()
        track = audioTrack
        // Перевод для собеседника звучит из динамика телефона, даже когда подключён наушник:
        // наушник в ухе владельца, собеседник его не слышит.
        if (phoneSpeaker) builtInSpeaker()?.let { runCatching { audioTrack.setPreferredDevice(it) } }
        try {
            audioTrack.write(stereo, 0, stereo.size)
            audioTrack.play()
            // Конец звучания — по позиции воспроизведения, а не по часам от play(): трек
            // стартует с задержкой. Хвост покрывает задержку вывода Bluetooth (A2DP),
            // иначе конец перевода снова попадает в микрофон.
            val frames = stereo.size / 2
            val durationMs = frames * 1000L / sampleRate
            val deadline = SystemClock.elapsedRealtime() + durationMs + HEAD_WAIT_SLACK_MS
            while (audioTrack.playState == AudioTrack.PLAYSTATE_PLAYING &&
                audioTrack.playbackHeadPosition < frames &&
                SystemClock.elapsedRealtime() < deadline
            ) {
                delay(HEAD_POLL_MS)
            }
            delay(TAIL_MS)
        } finally {
            track = null
            runCatching { audioTrack.stop() }
            audioTrack.release()
        }
    }

    private fun builtInSpeaker(): AudioDeviceInfo? =
        (appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
            ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    private companion object {
        const val TAG = "EarSplitPlayer"
        const val SYNTH_TIMEOUT_MS = 15_000L
        const val TAIL_MS = 350L
        const val HEAD_POLL_MS = 20L
        const val HEAD_WAIT_SLACK_MS = 1_000L
    }
}
