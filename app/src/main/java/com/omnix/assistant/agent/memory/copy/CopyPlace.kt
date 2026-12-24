package com.omnix.assistant.agent.memory.copy

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import javax.inject.Inject

/** Куда ложится готовая, уже зашифрованная копия. */
interface CopyPlace {
    /** true — копия на месте. */
    suspend fun put(file: File): Boolean

    /** Убрать прежние копии; true — убраны все, до которых OMNIX может дотянуться. */
    suspend fun erase(): Boolean
}

/**
 * «Загрузки → OMNIX» в памяти телефона. Удаление приложения эту папку не трогает, разрешений не нужно.
 * После переустановки Android не считает прежние файлы своими: OMNIX их не видит и не перезапишет,
 * человек сам выбирает файл, чтобы вернуть память.
 */
class PhoneCopyPlace @Inject constructor(@ApplicationContext private val context: Context) : CopyPlace {

    private val files get() = MediaStore.Downloads.EXTERNAL_CONTENT_URI

    override suspend fun put(file: File): Boolean {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$PREFIX${LocalDate.now()}$EXTENSION")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, FOLDER)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = tried("insert") { resolver.insert(files, values) } ?: return false
        val written = tried("write") {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        } != null
        if (!written) {
            tried("drop") { resolver.delete(uri, null, null) }
            return false
        }
        tried("publish") { resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) }
        // Предыдущая остаётся на случай, если новая окажется испорченной.
        own().drop(KEPT).forEach { old -> tried("rotate") { resolver.delete(old, null, null) } }
        return true
    }

    override suspend fun erase(): Boolean = own().all { uri -> tried("erase") { context.contentResolver.delete(uri, null, null) } != null }

    /** Копии этой установки, новые первыми. */
    private fun own(): List<Uri> = tried("list") {
        context.contentResolver.query(
            files,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.OWNER_PACKAGE_NAME} = ?",
            arrayOf("$FOLDER/", "$PREFIX%", context.packageName),
            "${MediaStore.Downloads._ID} DESC"
        )?.use { rows -> buildList { while (rows.moveToNext()) add(ContentUris.withAppendedId(files, rows.getLong(0))) } }
    }.orEmpty()

    private companion object {
        val FOLDER = "${Environment.DIRECTORY_DOWNLOADS}/OMNIX"
        const val PREFIX = "omnix-memory-"
        const val EXTENSION = ".omnixmem"
        const val KEPT = 2
    }
}

/** Файл, который человек сам создал в Google Drive или другом облаке: доступ у OMNIX только к нему. */
class CloudCopyPlace @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notes: CopyNotes
) : CopyPlace {

    override suspend fun put(file: File): Boolean {
        val uri = notes.cloud?.let(Uri::parse) ?: return false
        return tried("cloud") {
            context.contentResolver.openOutputStream(uri, "wt")?.use { out -> file.inputStream().use { it.copyTo(out) } }
        } != null
    }

    /** Прежнее содержимое заменит следующая копия; здесь — файлы, из которых память возвращали. */
    override suspend fun erase(): Boolean {
        notes.opened.forEach { tried("opened") { DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(it)) } }
        notes.opened = emptySet()
        return true
    }
}

/** Сохранить доступ к выбранному файлу после перезапуска; хранилище может его и не дать. */
fun Context.keepAccess(uri: Uri) {
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    tried("access") { contentResolver.takePersistableUriPermission(uri, flags) }
}

/** Чужое приложение (облако, хранилище) может отказать чем угодно: копия просто не удалась. */
private inline fun <T> tried(step: String, action: () -> T?): T? = try {
    action()
} catch (e: IOException) {
    failed(step, e)
} catch (e: SecurityException) {
    failed(step, e)
} catch (e: IllegalArgumentException) {
    failed(step, e)
} catch (e: IllegalStateException) {
    failed(step, e)
} catch (e: UnsupportedOperationException) {
    failed(step, e)
}

private fun failed(step: String, e: Exception): Nothing? {
    Log.w("OmnixCopy", "$step: ${e.javaClass.simpleName}")
    return null
}
