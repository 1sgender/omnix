package com.omnix.assistant.voice.conversation

import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.omnix.assistant.core.locale.AppLanguage
import com.omnix.assistant.voice.offline.OfflineSpeechModelStore
import com.omnix.assistant.voice.offline.OfflineSpeechModels
import com.omnix.assistant.voice.offline.SpeechChunks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Свой туркменский голос OMNIX для переводчика «по наушнику на каждого». У системных
 * движков туркменского нет, а общий голос ([com.omnix.assistant.voice.offline.OfflineVoice])
 * умеет только играть в динамик на языке приложения. [EarSplitPlayer] нужен звук
 * отсчётами, чтобы развести его по ушам, поэтому здесь свой движок Piper (sherpa-onnx)
 * с теми же настройками туркменского голоса. Живёт, пока идёт разговор.
 */
class TranslatorOwnVoice(private val store: OfflineSpeechModelStore) {

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "omnix-translator-voice") }

    /** Только на [worker]. */
    private var engine: OfflineTts? = null

    /** Голос сломался в этом разговоре: дальше перевод только на экране. */
    @Volatile
    private var broken = false

    /** Голос скачан и язык — туркменский. */
    fun canSpeak(language: String): Boolean =
        !broken && !worker.isShutdown && AppLanguage.fromCode(language) == AppLanguage.TK &&
            store.isInstalled(OfflineSpeechModels.TK_VOICE)

    /** Моно PCM 16 бит; null — синтез не удался. */
    suspend fun synthesize(text: String): PcmWav.Decoded? = try {
        val task = worker.submit(Callable { generate(text) })
        runInterruptible(Dispatchers.IO) { task.get() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "own voice failed: ${e.javaClass.simpleName}")
        null
    }

    fun release() {
        if (worker.isShutdown) return
        worker.execute {
            engine?.let { runCatching { it.release() } }
            engine = null
        }
        worker.shutdown()
    }

    private fun generate(text: String): PcmWav.Decoded? {
        val tts = engine ?: load() ?: run {
            broken = true
            return null
        }
        return try {
            val parts = SpeechChunks.split(text)
                .map { tts.generate(it, 0, 1f).samples }
                .filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            val all = FloatArray(parts.sumOf { it.size })
            var offset = 0
            for (part in parts) {
                part.copyInto(all, offset)
                offset += part.size
            }
            PcmWav.Decoded(PcmWav.fromFloat(all), tts.sampleRate(), channels = 1)
        } catch (e: Exception) {
            Log.w(TAG, "own voice synthesis failed: ${e.javaClass.simpleName}")
            broken = true
            null
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "sherpa native library missing: ${e.javaClass.simpleName}")
            broken = true
            null
        }
    }

    private fun load(): OfflineTts? {
        val dir = store.dirOf(OfflineSpeechModels.TK_VOICE)
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = "${dir.path}/model.onnx",
                    tokens = "${dir.path}/tokens.txt",
                    dataDir = "${dir.path}/espeak-ng-data",
                    // Настройки чёткости туркменского голоса, как в OfflineVoice (выбор владельца 2026-11-06).
                    noiseScale = 0.3f,
                    noiseScaleW = 0.5f,
                    lengthScale = 1.15f
                ),
                numThreads = THREADS,
                debug = false,
                provider = "cpu"
            ),
            maxNumSentences = 1
        )
        return runCatching { OfflineTts(config = config) }
            .onFailure { Log.w(TAG, "cannot load own voice: ${it.javaClass.simpleName}") }
            .getOrNull()
            ?.also { engine = it }
    }

    private companion object {
        const val TAG = "TranslatorOwnVoice"
        const val THREADS = 2
    }
}
