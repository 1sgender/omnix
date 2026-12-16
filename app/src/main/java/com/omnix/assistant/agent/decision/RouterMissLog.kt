package com.omnix.assistant.agent.decision

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Журнал промахов быстрых команд: фразы, которые быстрый разбор не понял, а облачный
 * ИИ превратил в команду телефона (или которые понялись только после исправления
 * опечаток). По нему разработчик чинит целые группы фраз сразу, а не по одной.
 * Хранится только на телефоне.
 */
interface RouterMissLog {
    suspend fun record(text: String, kind: String, detail: String)

    companion object {
        val NONE: RouterMissLog = object : RouterMissLog {
            override suspend fun record(text: String, kind: String, detail: String) = Unit
        }
    }
}

/** Файл Android/data/<пакет>/files/router_misses.tsv — забирается по USB (adb pull). */
@Singleton
class FileRouterMissLog @Inject constructor(
    @ApplicationContext private val context: Context
) : RouterMissLog {

    override suspend fun record(text: String, kind: String, detail: String) = withContext(Dispatchers.IO) {
        try {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val file = File(dir, FILE_NAME)
            if (file.length() > MAX_BYTES) {
                // Оставляем вторую половину: свежие промахи важнее старых.
                val tail = file.readText().takeLast((MAX_BYTES / 2).toInt())
                file.writeText(tail.substringAfter('\n'))
            }
            file.appendText("${System.currentTimeMillis()}\t$kind\t${clean(text)}\t${clean(detail)}\n")
        } catch (e: Exception) {
            Log.w(TAG, "miss log: ${e.javaClass.simpleName}")
        }
        Unit
    }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').take(MAX_FIELD)

    private companion object {
        const val TAG = "RouterMissLog"
        const val FILE_NAME = "router_misses.tsv"
        const val MAX_BYTES = 256L * 1024
        const val MAX_FIELD = 400
    }
}
