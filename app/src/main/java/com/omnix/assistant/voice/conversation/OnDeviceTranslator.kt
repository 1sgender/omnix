package com.omnix.assistant.voice.conversation

import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Перевод на самом телефоне (ML Kit, 17.12): без интернета и за доли секунды. Запасной путь к
 * переводу на сервере: тот качественнее и держит нить разговора, но через VPN бывает медленным,
 * а без интернета не работает вовсе. Туркменского, казахского и узбекского у ML Kit нет —
 * для них только сервер. Модель языка (~30 МБ) качается один раз, при первом разговоре.
 */
class OnDeviceTranslator {

    private val clients = ConcurrentHashMap<String, Translator>()

    /** Модели пары уже на телефоне — переводить можно сразу. */
    private val ready = ConcurrentHashMap.newKeySet<String>()

    /** Есть ли язык у ML Kit вообще. */
    fun knows(language: String): Boolean = mlKit(language) != null

    fun supports(source: String?, target: String): Boolean =
        mlKit(source) != null && mlKit(target) != null && mlKit(source) != mlKit(target)

    /** Модели пары скачаны — перевод на телефоне возможен прямо сейчас. */
    fun isReady(source: String?, target: String): Boolean = key(source, target)?.let { it in ready } == true

    /** Модели пары лежат на телефоне. В отличие от [isReady] ничего не качает и помнит прошлые запуски. */
    suspend fun isDownloaded(source: String?, target: String): Boolean {
        if (isReady(source, target)) return true
        return listOf(mlKit(source) ?: return false, mlKit(target) ?: return false).all { language ->
            // Английский встроен в библиотеку.
            language == TranslateLanguage.ENGLISH ||
                await(RemoteModelManager.getInstance().isModelDownloaded(TranslateRemoteModel.Builder(language).build())) == true
        }
    }

    /** Начинает качать модели пары заранее, чтобы первая фраза не ждала. */
    suspend fun prepare(source: String?, target: String): Boolean {
        val client = client(source, target) ?: return false
        val key = key(source, target) ?: return false
        if (key in ready) return true
        val ok = await(client.downloadModelIfNeeded(DownloadConditions.Builder().build())) != null
        if (ok) {
            ready += key
            Log.i(TAG, "on-device models ready: $key")
        }
        return ok
    }

    /** Перевод; null — пара не поддерживается, модели ещё не скачаны или сбой. */
    suspend fun translate(text: String, source: String?, target: String): String? {
        val key = key(source, target) ?: return null
        if (key !in ready) return null
        val client = client(source, target) ?: return null
        return withTimeoutOrNull(TRANSLATE_TIMEOUT_MS) { await(client.translate(text)) }
            ?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun release() {
        clients.values.forEach { runCatching { it.close() } }
        clients.clear()
    }

    private fun key(source: String?, target: String): String? {
        val from = mlKit(source) ?: return null
        val to = mlKit(target) ?: return null
        return if (from == to) null else "$from>$to"
    }

    private fun client(source: String?, target: String): Translator? {
        val key = key(source, target) ?: return null
        val from = mlKit(source) ?: return null
        val to = mlKit(target) ?: return null
        return clients.getOrPut(key) {
            Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build())
        }
    }

    private suspend fun <T> await(task: Task<T>): T? = try {
        suspendCancellableCoroutine { cont ->
            task.addOnSuccessListener { cont.resume(it) }
            task.addOnFailureListener {
                Log.w(TAG, "on-device translation failed: ${it.javaClass.simpleName}")
                cont.resume(null)
            }
            task.addOnCanceledListener { cont.resume(null) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "on-device translation failed: ${e.javaClass.simpleName}")
        null
    }

    private companion object {
        const val TAG = "OnDeviceTranslator"
        const val TRANSLATE_TIMEOUT_MS = 3_000L

        fun mlKit(code: String?): String? {
            val c = code?.lowercase()?.substringBefore('-') ?: return null
            if (c == "auto") return null
            return TranslateLanguage.fromLanguageTag(c)
        }
    }
}
