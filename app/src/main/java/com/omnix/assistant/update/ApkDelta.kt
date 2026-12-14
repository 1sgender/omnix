package com.omnix.assistant.update

import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.InflaterInputStream

/**
 * Сборка нового APK из установленного и дельты OXD1 (её делает `scripts/apkdelta.py` в CI).
 *
 * В APK OMNIX ~157 МБ — модели и нативные библиотеки, которые между сборками не меняются;
 * правки кода — classes.dex и ресурсы (~6 МБ). При слабом интернете владельца полный APK
 * качался часами, дельта — минуты. Результат проверяется по SHA-256 из дельты: это байт-в-байт
 * тот же подписанный APK, что опубликован в релизе, поэтому подпись остаётся действительной,
 * а [AppUpdateManager] всё равно сверяет сертификат перед установкой.
 *
 * Формат (big-endian): "OXD1" | u64 размер | SHA-256 нового | SHA-256 старого | deflate-поток
 * операций: 0x01 COPY u64 смещение u64 длина, 0x02 DATA u32 длина + байты, 0x00 END.
 */
object ApkDelta {

    private val MAGIC = byteArrayOf('O'.code.toByte(), 'X'.code.toByte(), 'D'.code.toByte(), '1'.code.toByte())
    private const val OP_END = 0
    private const val OP_COPY = 1
    private const val OP_DATA = 2
    private const val BUFFER = 64 * 1024

    /**
     * Собирает [output] из [oldApk] и [patch]. Бросает [IOException], если дельта не от этого APK,
     * повреждена или результат не совпал с ожидаемым; недособранный файл удаляется.
     */
    fun apply(oldApk: File, patch: File, output: File) {
        try {
            applyChecked(oldApk, patch, output)
        } catch (e: IOException) {
            output.delete()
            throw e
        } catch (e: RuntimeException) {
            output.delete()
            throw IOException("дельта повреждена: ${e.message}", e)
        }
    }

    private fun applyChecked(oldApk: File, patch: File, output: File) {
        DataInputStream(FileInputStream(patch).buffered()).use { header ->
            val magic = ByteArray(4).also { header.readFully(it) }
            if (!magic.contentEquals(MAGIC)) throw IOException("не дельта OXD1")
            val newSize = header.readLong()
            val newSha = ByteArray(32).also { header.readFully(it) }
            val oldSha = ByteArray(32).also { header.readFully(it) }
            if (!sha256(oldApk).contentEquals(oldSha)) throw IOException("дельта сделана не от установленного APK")

            val digest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            RandomAccessFile(oldApk, "r").use { old ->
                DigestOutputStream(BufferedOutputStream(FileOutputStream(output), BUFFER), digest).use { out ->
                    val ops = DataInputStream(InflaterInputStream(header, java.util.zip.Inflater(), BUFFER))
                    val buffer = ByteArray(BUFFER)
                    loop@ while (true) {
                        when (val op = ops.read()) {
                            OP_END -> break@loop
                            OP_COPY -> {
                                val offset = ops.readLong()
                                var left = ops.readLong()
                                if (offset < 0 || left < 0 || offset + left > old.length()) throw IOException("копия вне старого APK")
                                old.seek(offset)
                                while (left > 0) {
                                    val n = old.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                                    if (n < 0) throw EOFException("старый APK короче ожидаемого")
                                    out.write(buffer, 0, n)
                                    left -= n
                                    written += n
                                }
                            }
                            OP_DATA -> {
                                var left = ops.readInt()
                                if (left < 0) throw IOException("отрицательная длина вставки")
                                while (left > 0) {
                                    val n = ops.read(buffer, 0, minOf(left, buffer.size))
                                    if (n < 0) throw EOFException("дельта обрезана")
                                    out.write(buffer, 0, n)
                                    left -= n
                                    written += n
                                }
                            }
                            -1 -> throw EOFException("дельта обрезана")
                            else -> throw IOException("неизвестная операция $op")
                        }
                        if (written > newSize) throw IOException("результат длиннее ожидаемого")
                    }
                }
            }
            if (written != newSize || !digest.digest().contentEquals(newSha)) {
                throw IOException("собранный APK не совпал с опубликованным")
            }
        }
    }

    internal fun sha256(file: File): ByteArray = FileInputStream(file).use { sha256(it) }

    private fun sha256(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest()
    }

    /**
     * Адрес дельты рядом с полным APK релиза: `.../OMNIX-staging.apk` →
     * `.../OMNIX-staging.<текущий>-to-<новый>.apkdelta`. null — адрес не похож на APK.
     */
    fun deltaUrl(fullApkUrl: String, fromVersion: Long, toVersion: Long): String? {
        if (!fullApkUrl.endsWith(".apk") || fromVersion <= 0 || toVersion <= fromVersion) return null
        return fullApkUrl.removeSuffix(".apk") + ".$fromVersion-to-$toVersion.apkdelta"
    }
}
