package com.omnix.assistant.voice.conversation

import android.content.Context
import com.omnix.assistant.voice.offline.LocalSpeechRecognizer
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

/**
 * Языки, которые телефон понимает и переводит сам. Русский и туркменский распознают модели OMNIX,
 * остальные — скачанный язык Google; переводит модель на телефоне ([OnDeviceTranslator]).
 */
class OfflineLanguages(context: Context, private val localSpeech: LocalSpeechRecognizer) {

    private val packs = SpeechPacks(context)
    val words = OnDeviceTranslator()

    suspend fun speech(language: String): SpeechPackStatus {
        if (localSpeech.isReady(language)) return SpeechPackStatus.INSTALLED
        val tag = SpeechPacks.tagFor(language)
        return if (tag == null || !packs.available) SpeechPackStatus.UNSUPPORTED else packs.status(tag)
    }

    suspend fun hears(language: String): Boolean = speech(language) == SpeechPackStatus.INSTALLED

    suspend fun gap(theirs: String?, mine: String): OfflineGap? = OfflineGap.of(
        theirs = theirs,
        speech = theirs?.let { speech(it) } ?: SpeechPackStatus.UNKNOWN,
        translates = words.supports(theirs, mine),
        wordsReady = words.isDownloaded(theirs, mine)
    )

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
