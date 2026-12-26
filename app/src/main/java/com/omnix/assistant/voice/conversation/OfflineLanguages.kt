package com.omnix.assistant.voice.conversation

import android.content.Context
import com.omnix.assistant.voice.offline.LocalSpeechRecognizer
import com.omnix.assistant.voice.offline.OfflineSpeechModelStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Чего не хватает, чтобы переводить без интернета. */
enum class OfflineGap {
    /** Язык собеседника не выбран: по звуку короткой фразы телефон его путает. */
    PICK_LANGUAGE,

    /** Телефон этот язык не распознаёт или не переводит. */
    ONLINE_ONLY,

    /** Язык можно скачать. */
    DOWNLOAD;

    companion object {
        /** [speech] — распознавание языка собеседника на телефоне, [translates] и [wordsReady] — перевод пары. */
        fun of(theirs: String?, speech: SpeechPackStatus, translates: Boolean, wordsReady: Boolean): OfflineGap? = when {
            theirs == null -> PICK_LANGUAGE
            !translates || speech == SpeechPackStatus.UNSUPPORTED -> ONLINE_ONLY
            speech != SpeechPackStatus.INSTALLED || !wordsReady -> DOWNLOAD
            else -> null
        }
    }
}

/** Готов ли телефон переводить пару без интернета. [onlineOnly] — языки, которым интернет нужен всегда. */
data class OfflineCheck(val gap: OfflineGap?, val onlineOnly: List<String>)

/**
 * Языки, которые телефон понимает и переводит сам. Русский и туркменский распознают модели OMNIX,
 * остальные — скачанный язык Google; переводит модель на телефоне ([OnDeviceTranslator]).
 */
class OfflineLanguages(
    context: Context,
    private val localSpeech: LocalSpeechRecognizer,
    private val store: OfflineSpeechModelStore,
    val words: OnDeviceTranslator = OnDeviceTranslator(),
    private val voices: SystemVoices = SystemVoices(context)
) {

    private val packs = SpeechPacks(context)

    suspend fun speech(language: String): SpeechPackStatus {
        if (localSpeech.isReady(language)) return SpeechPackStatus.INSTALLED
        val tag = SpeechPacks.tagFor(language)
        return if (tag == null || !packs.available) SpeechPackStatus.UNSUPPORTED else packs.status(tag)
    }

    suspend fun hears(language: String): Boolean = speech(language) == SpeechPackStatus.INSTALLED

    /** Прозвучит ли перевод на этом языке без интернета. Не узнали — не пугаем. */
    suspend fun speaks(language: String): Boolean =
        TranslatorOwnVoice.isInstalled(store, language) || voices.speakOffline(language) != false

    suspend fun check(theirs: String?, mine: String): OfflineCheck {
        val heard = theirs?.let { speech(it) } ?: SpeechPackStatus.UNKNOWN
        val gap = OfflineGap.of(theirs, heard, words.supports(theirs, mine), words.isDownloaded(theirs, mine))
        if (gap != OfflineGap.ONLINE_ONLY) return OfflineCheck(gap, emptyList())
        val guilty = listOfNotNull(
            theirs?.takeIf { !words.knows(it) || heard == SpeechPackStatus.UNSUPPORTED },
            mine.takeUnless(words::knows)
        )
        return OfflineCheck(gap, guilty)
    }

    /**
     * Открывает модель перевода заранее, чтобы первая фраза не ждала. Без [mayDownload] — только
     * уже скачанную: выбрав «Без интернета», человек качает сам, кнопкой.
     */
    suspend fun warmUp(source: String?, target: String, mayDownload: Boolean) {
        if (!words.supports(source, target)) return
        if (mayDownload || words.isDownloaded(source, target)) words.prepare(source, target)
    }

    /** Скачивает распознавание и перевод языка; false — не вышло. */
    suspend fun download(theirs: String, mine: String, onPercent: (Int) -> Unit): Boolean = coroutineScope {
        val translation = async {
            !words.supports(theirs, mine) || withTimeoutOrNull(WAIT_MS) { words.prepare(theirs, mine) } == true
        }
        (hears(theirs) || downloadSpeech(theirs, onPercent)) && translation.await()
    }

    private suspend fun downloadSpeech(language: String, onPercent: (Int) -> Unit): Boolean {
        val tag = SpeechPacks.tagFor(language) ?: return false
        val accepted = CompletableDeferred<Boolean>()
        packs.download(tag, onPercent) { accepted.complete(it) }
        if (!accepted.await()) return false
        // Система качает язык в фоне и о конце может не сообщить.
        return withTimeoutOrNull(WAIT_MS) {
            while (packs.status(tag) != SpeechPackStatus.INSTALLED) delay(POLL_MS)
            true
        } == true
    }

    private companion object {
        const val WAIT_MS = 180_000L
        const val POLL_MS = 3_000L
    }
}
