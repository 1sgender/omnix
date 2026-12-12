package com.omnix.assistant.update

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.DeflaterOutputStream
import kotlin.random.Random

class ApkDeltaTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** Дельта в формате scripts/apkdelta.py: новый = old[100..100+5000] + вставка + old[0..50]. */
    private fun patchFor(old: ByteArray, insert: ByteArray, expected: ByteArray): ByteArray {
        val ops = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(ops)).use { out ->
            out.writeByte(1); out.writeLong(100); out.writeLong(5000)
            out.writeByte(2); out.writeInt(insert.size); out.write(insert)
            out.writeByte(1); out.writeLong(0); out.writeLong(50)
            out.writeByte(0)
        }
        val header = ByteArrayOutputStream()
        DataOutputStream(header).use { out ->
            out.write("OXD1".toByteArray())
            out.writeLong(expected.size.toLong())
            out.write(sha(expected))
            out.write(sha(old))
        }
        return header.toByteArray() + ops.toByteArray()
    }

    private fun fixture(): Triple<ByteArray, ByteArray, ByteArray> {
        val old = Random(1).nextBytes(10_000)
        val insert = Random(2).nextBytes(3_000)
        val expected = old.copyOfRange(100, 5100) + insert + old.copyOfRange(0, 50)
        return Triple(old, insert, expected)
    }

    @Test
    fun `delta rebuilds the published apk byte for byte`() {
        val (old, insert, expected) = fixture()
        val oldFile = tmp.newFile("old.apk").apply { writeBytes(old) }
        val patch = tmp.newFile("p.apkdelta").apply { writeBytes(patchFor(old, insert, expected)) }
        val out = File(tmp.root, "new.apk")
        ApkDelta.apply(oldFile, patch, out)
        assertArrayEquals(expected, out.readBytes())
    }

    @Test
    fun `delta made from another apk is refused and leaves no file`() {
        val (old, insert, expected) = fixture()
        val otherFile = tmp.newFile("other.apk").apply { writeBytes(Random(9).nextBytes(10_000)) }
        val patch = tmp.newFile("p.apkdelta").apply { writeBytes(patchFor(old, insert, expected)) }
        val out = File(tmp.root, "new.apk")
        try {
            ApkDelta.apply(otherFile, patch, out)
            fail("ожидалась ошибка")
        } catch (_: IOException) {
            assertFalse(out.exists())
        }
    }

    @Test
    fun `wrong expected hash is refused`() {
        val (old, insert, expected) = fixture()
        val oldFile = tmp.newFile("old.apk").apply { writeBytes(old) }
        val patch = tmp.newFile("p.apkdelta").apply {
            writeBytes(patchFor(old, insert, expected).also { it[20] = (it[20] + 1).toByte() })
        }
        val out = File(tmp.root, "new.apk")
        try {
            ApkDelta.apply(oldFile, patch, out)
            fail("ожидалась ошибка")
        } catch (_: IOException) {
            assertFalse(out.exists())
        }
    }

    @Test
    fun `delta url sits next to the full apk`() {
        assertEquals(
            "https://github.com/1sgender/omnix/releases/download/staging/OMNIX-staging.703-to-705.apkdelta",
            ApkDelta.deltaUrl("https://github.com/1sgender/omnix/releases/download/staging/OMNIX-staging.apk", 703, 705)
        )
        assertNull(ApkDelta.deltaUrl("https://github.com/x/OMNIX-staging.apk", 705, 705))
        assertNull(ApkDelta.deltaUrl("https://github.com/x/OMNIX-staging.zip", 1, 2))
    }
}
