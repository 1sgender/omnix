package com.omnix.assistant.voice.conversation

import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.omnix.assistant.core.locale.AppLanguage
import com.omnix.assistant.voice.offline.OfflineSpeechModel
import com.omnix.assistant.voice.offline.OfflineSpeechModelStore
import com.omnix.assistant.voice.offline.OfflineSpeechModels
import com.omnix.assistant.voice.offline.SpeechChunks
import com.omnix.assistant.voice.offline.VoicePostFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Свой голос OMNIX (голос диктора) для переводчика — туркменский и русский, как у ассистента
 * ([com.omnix.assistant.voice.offline.OfflineVoice]). Раньше переводчик говорил своим голосом
 * только по-туркменски, а русский перевод читал системный голос Google (замечание владельца
 * 17.12). [EarSplitPlayer] нужен звук отсчётами, поэтому здесь свой движок Piper (sherpa-onnx)
 * с теми же настройками голосов. Живёт, пока идёт разговор.
 */
class TranslatorOwnVoice(private val store: OfflineSpeechModelStore) {

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "omnix-translator-voice") }

    /** Только на [worker]. */
    private val engines = HashMap<AppLanguage, OfflineTts>()

    /** Голоса, сломавшиеся в этом разговоре: дальше для них системный голос или только экран. */
    private val broken = ConcurrentHashMap.newKeySet<AppLanguage>()

    /** Свой голос для языка скачан и не ломался. */
    fun canSpeak(language: String): Boolean {
        val lang = AppLanguage.fromCode(language) ?: return false
        return lang !in broken && !worker.isShutdown && isInstalled(store, language)
    }

    /** Моно PCM 16 бит; null — синтез не удался. [speed] 1.0 — обычный темп. */
    suspend fun synthesize(text: String, language: String, speed: Float = 1f): PcmWav.Decoded? {
        val lang = AppLanguage.fromCode(language) ?: return null
        return try {
            val task = worker.submit(Callable { generate(text, lang, speed) })
            runInterruptible(Dispatchers.IO) { task.get() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "own voice failed: ${e.javaClass.simpleName}")
            null
        }
    }

    fun release() {
        if (worker.isShutdown) return
        worker.execute {
            engines.values.forEach { runCatching { it.release() } }
            engines.clear()
        }
        worker.shutdown()
    }

    private fun generate(text: String, language: AppLanguage, speed: Float): PcmWav.Decoded? {
        val tts = engines[language] ?: load(language) ?: run {
            broken += language
            return null
        }
        return try {
            val parts = SpeechChunks.split(text)
                .map { tts.generate(it, 0, speed.coerceIn(0.5f, 2f)).samples }
                .filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            var all = FloatArray(parts.sumOf { it.size })
            var offset = 0
            for (part in parts) {
                part.copyInto(all, offset)
                offset += part.size
            }
            // Русский голос обучен на любительских записях: срезаем гул и шипение, как ассистент.
            if (language == AppLanguage.RU) all = VoicePostFilter(tts.sampleRate()).process(all)
            PcmWav.Decoded(PcmWav.fromFloat(all), tts.sampleRate(), channels = 1)
        } catch (e: Exception) {
            Log.w(TAG, "own voice synthesis failed: ${e.javaClass.simpleName}")
            broken += language
            null
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "sherpa native library missing: ${e.javaClass.simpleName}")
            broken += language
            null
        }
    }

    private fun load(language: AppLanguage): OfflineTts? {
        val model = modelFor(language) ?: return null
        val dir = store.dirOf(model)
        // Настройки голосов — как в OfflineVoice (выбор владельца: туркменский 2026-11-06).
        val lengthScale = if (language == AppLanguage.RU) 1.1f else 1.15f
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = "${dir.path}/model.onnx",
                    tokens = "${dir.path}/tokens.txt",
                    dataDir = "${dir.path}/espeak-ng-data",
                    noiseScale = 0.3f,
                    noiseScaleW = 0.5f,
                    lengthScale = lengthScale
                ),
                numThreads = THREADS,
                debug = false,
                provider = "cpu"
            ),
            maxNumSentences = 1
        )
        return runCatching { OfflineTts(config = config) }
            .onFailure { Log.w(TAG, "cannot load own voice ${language.code}: ${it.javaClass.simpleName}") }
            .getOrNull()
            ?.also {
                engines[language] = it
                Log.i(TAG, "own voice ready: ${language.code}")
            }
    }

    companion object {
        private const val TAG = "TranslatorOwnVoice"
        private const val THREADS = 2

        /** Голос OMNIX для языка лежит на телефоне. */
        fun isInstalled(store: OfflineSpeechModelStore, language: String): Boolean =
            AppLanguage.fromCode(language)?.let(::modelFor)?.let(store::isInstalled) == true

        private fun modelFor(language: AppLanguage): OfflineSpeechModel? = when (language) {
            AppLanguage.TK -> OfflineSpeechModels.TK_VOICE
            AppLanguage.RU -> OfflineSpeechModels.RU_VOICE
            else -> null
        }
    }
}
