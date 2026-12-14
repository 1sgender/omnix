package com.omnix.assistant.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.omnix.assistant.R
import java.io.File
import java.security.MessageDigest

/** Ранее запущенная загрузка: переживает перезапуск приложения. */
data class PendingUpdate(
    val downloadId: Long,
    val versionCode: Long,
    val expectedBytes: Long,
    val status: Int
)

/** Снимок хода загрузки для UI. totalBytes = 0 — размер ещё неизвестен. */
data class DownloadProgress(
    val bytesSoFar: Long,
    val totalBytes: Long,
    val status: Int
)

/**
 * Загрузка и установка APK обновления.
 *
 * Канал — системный DownloadManager (докачка, ретраи и видимый прогресс
 * из коробки, переживает смерть процесса). Установка — через FileProvider:
 * Android 7+ запрещает отдавать установщику file:// URI.
 *
 * Файл лежит в app-specific external storage — разрешение на хранилище
 * не требуется. Для установки нужен REQUEST_INSTALL_PACKAGES (manifest)
 * и разовое согласие пользователя в системных настройках.
 */
class AppUpdateManager(private val context: Context) {

    companion object {
        const val APK_FILE_NAME = "omnix-update.apk"
        const val DELTA_FILE_NAME = "omnix-update.apkdelta"
        private const val PREFS = "omnix_app_update"
        private const val DELTA_PREFS = "omnix_app_update_delta"
        private const val KEY_IS_DELTA = "is_delta"
        private const val KEY_DELTA_BROKEN_VERSION = "delta_broken_version"
        private const val PROBE_TIMEOUT_MS = 15_000
        private const val KEY_DOWNLOAD_ID = "download_id"
        private const val KEY_VERSION = "version_code"
        private const val KEY_EXPECTED_BYTES = "expected_bytes"
    }

    private val downloadManager: DownloadManager
        get() = context.getSystemService(DownloadManager::class.java)

    private fun prefs() =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun currentVersionCode(): Long {
        val packageManager = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(context.packageName, 0)
        }
        return PackageInfoCompat.getLongVersionCode(info)
    }

    fun updateFile(): File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
        APK_FILE_NAME
    )

    fun deltaFile(): File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
        DELTA_FILE_NAME
    )

    /**
     * Сколько на самом деле скачается: размер дельты, если она есть, иначе полный APK.
     * Сетевой HEAD-запрос — звать не из главного потока.
     */
    fun downloadSize(info: AppLatestInfo): Long = findDelta(info)?.second ?: info.sizeBytes

    /**
     * Дельта от установленной версии к [info], если она опубликована: (адрес, размер).
     * Сетевой HEAD-запрос — звать не из главного потока.
     */
    private fun findDelta(info: AppLatestInfo): Pair<String, Long>? {
        if (deltaPrefs().getLong(KEY_DELTA_BROKEN_VERSION, -1) == info.versionCode) return null
        val url = ApkDelta.deltaUrl(info.url, currentVersionCode(), info.versionCode) ?: return null
        if (!isTrustedUpdateUrl(url)) return null
        return try {
            val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = true
                connectTimeout = PROBE_TIMEOUT_MS
                readTimeout = PROBE_TIMEOUT_MS
            }
            try {
                val size = connection.contentLengthLong
                if (connection.responseCode == 200 && size > 0) url to size else null
            } finally {
                connection.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun deltaPrefs() =
        context.getSharedPreferences(DELTA_PREFS, Context.MODE_PRIVATE)

    /**
     * Ставит загрузку в очередь, стирая предыдущую. Возвращает downloadId.
     * Если опубликована дельта от установленной версии, качается она (мегабайты вместо
     * ~160 МБ); полный APK собирается из неё в [prepareInstallFile].
     */
    fun enqueueDownload(info: AppLatestInfo): Long {
        clearPending()
        deltaFile().delete()
        updateFile().delete()
        val delta = findDelta(info)
        val request = DownloadManager.Request(Uri.parse(delta?.first ?: info.url))
            .setTitle(context.getString(R.string.omnix_update_download_title))
            .setDescription(context.getString(R.string.omnix_update_download_desc))
            // VISIBLE скрывал уведомление сразу после завершения: выйдя из
            // приложения, пользователь не видел, что APK уже скачан.
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            .setDestinationInExternalFilesDir(
                context,
                Environment.DIRECTORY_DOWNLOADS,
                if (delta != null) DELTA_FILE_NAME else APK_FILE_NAME
            )
            .setAllowedOverMetered(true)
            .setMimeType(if (delta != null) "application/octet-stream" else "application/vnd.android.package-archive")
        val id = downloadManager.enqueue(request)
        prefs().edit()
            .putLong(KEY_DOWNLOAD_ID, id)
            .putLong(KEY_VERSION, info.versionCode)
            .putLong(KEY_EXPECTED_BYTES, delta?.second ?: info.sizeBytes)
            .putBoolean(KEY_IS_DELTA, delta != null)
            .apply()
        return id
    }

    /**
     * Есть ли готовый к установке APK. Для скачанной дельты собирает его из установленного
     * APK (несколько секунд, звать из IO). Неудачная дельта помечается, и следующая попытка
     * качает полный APK.
     */
    @Synchronized
    fun prepareInstallFile(): Boolean {
        val target = updateFile()
        if (target.exists()) return true
        val stored = prefs()
        if (!stored.getBoolean(KEY_IS_DELTA, false)) return false
        val id = stored.getLong(KEY_DOWNLOAD_ID, -1)
        if (queryStatus(id) != DownloadManager.STATUS_SUCCESSFUL) return false
        val patch = deltaFile()
        if (!patch.exists()) return false
        return try {
            ApkDelta.apply(File(context.applicationInfo.sourceDir), patch, target)
            patch.delete()
            true
        } catch (_: Exception) {
            deltaPrefs().edit().putLong(KEY_DELTA_BROKEN_VERSION, stored.getLong(KEY_VERSION, -1)).apply()
            patch.delete()
            target.delete()
            false
        }
    }

    /**
     * Текущее состояние запомненной загрузки (статус перечитывается из
     * DownloadManager при каждом вызове). null — запоминать нечего.
     */
    fun pendingDownload(): PendingUpdate? {
        val stored = prefs()
        if (!stored.contains(KEY_DOWNLOAD_ID)) return null
        val id = stored.getLong(KEY_DOWNLOAD_ID, -1)
        val version = stored.getLong(KEY_VERSION, 0)
        val expected = stored.getLong(KEY_EXPECTED_BYTES, 0)
        val status = queryStatus(id)
        if (id < 0 || status == null) {
            clearPending()
            return null
        }
        return PendingUpdate(
            downloadId = id,
            versionCode = version,
            expectedBytes = expected,
            status = status
        )
    }

    /** Забывает загрузку и вычищает её из DownloadManager. */
    fun clearPending() {
        val stored = prefs()
        val id = stored.getLong(KEY_DOWNLOAD_ID, -1)
        stored.edit().clear().apply()
        if (id >= 0) {
            try {
                downloadManager.remove(id)
            } catch (_: Exception) {
                // Записи уже нет — нечего чистить.
            }
        }
    }

    fun canInstallUnknownApps(): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openUnknownSourcesSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /**
     * Скачанный APK — это тот же пакет, подписанный тем же сертификатом,
     * что и установленное приложение. Любая ошибка разбора — отказ.
     */
    private fun isSignedLikeThisApp(file: File): Boolean = try {
        val packageManager = context.packageManager
        val flag = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageArchiveInfo(
                file.absolutePath,
                PackageManager.PackageInfoFlags.of(flag.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageArchiveInfo(file.absolutePath, flag)
        }
        val installed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(flag.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(context.packageName, flag)
        }
        val archiveSigners = signerDigests(archive?.signingInfo)
        val installedSigners = signerDigests(installed.signingInfo)
        archive != null &&
            archive.packageName == context.packageName &&
            archiveSigners.isNotEmpty() &&
            archiveSigners == installedSigners
    } catch (_: Exception) {
        false
    }

    private fun signerDigests(info: SigningInfo?): Set<String> {
        val signers = info?.apkContentsSigners ?: return emptySet()
        val digest = MessageDigest.getInstance("SHA-256")
        return signers.map { signature ->
            digest.digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    /** Отправляет скачанный APK системному установщику. */
    fun installApk(): Boolean {
        val file = updateFile()
        if (!file.exists()) return false
        if (!isSignedLikeThisApp(file)) {
            // Чужой или повреждённый файл установщику не отдаём и не храним.
            file.delete()
            clearPending()
            return false
        }
        return try {
            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.update-provider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Снимок хода загрузки: байты, итог и статус (включая паузу —
     * STATUS_PAUSED, когда DownloadManager ждёт сеть или Wi-Fi).
     */
    fun queryProgress(id: Long): DownloadProgress? {
        if (id < 0) return null
        val cursor: Cursor = try {
            downloadManager.query(DownloadManager.Query().setFilterById(id))
        } catch (_: Exception) {
            return null
        }
        cursor.use {
            if (!it.moveToFirst()) return null
            val soFar = it.getLong(
                it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            )
            val total = it.getLong(
                it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            )
            val status = it.getInt(
                it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            )
            return DownloadProgress(
                bytesSoFar = soFar.coerceAtLeast(0L),
                totalBytes = if (total > 0) total else 0L,
                status = status
            )
        }
    }

    private fun queryStatus(id: Long): Int? {
        if (id < 0) return null
        val cursor: Cursor = try {
            downloadManager.query(DownloadManager.Query().setFilterById(id))
        } catch (_: Exception) {
            return null
        }
        cursor.use {
            if (!it.moveToFirst()) return null
            return it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
        }
    }
}
