package com.omnix.assistant.voice.audio

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** Сжатие фразы кодировщиком Android: проверить его можно только на телефоне. */
@RunWith(AndroidJUnit4::class)
class SpeechUploadInstrumentedTest {

    private val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test
    fun aPhraseBecomesASmallOggOfTheSameLength() {
        val phrase = ShortArray(RATE * SECONDS) { i -> (6_000 * sin(2 * PI * (200 + i / 80.0) * i / RATE)).toInt().toShort() }
        val ogg = SpeechUpload.encode(phrase, RATE, cache)

        assertEquals("OggS", String(ogg, 0, 4, Charsets.US_ASCII))
        assertTrue("size ${ogg.size}", ogg.size < phrase.size * 2 / 5)
        assertEquals("length by the file", SECONDS.toDouble(), playedSeconds(ogg), 0.2)
        // Так длину считает сервер: по отметке времени последней страницы.
        assertEquals("length by the last page", SECONDS.toDouble(), lastPageSeconds(ogg), 0.2)
        assertTrue("voice stays on the phone", cache.listFiles().orEmpty().none { it.name.startsWith("phrase") })
    }

    private fun playedSeconds(ogg: ByteArray): Double {
        val file = File.createTempFile("check", ".ogg", cache).apply { writeBytes(ogg) }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val format = extractor.getTrackFormat(0)
            assertEquals(MediaFormat.MIMETYPE_AUDIO_OPUS, format.getString(MediaFormat.KEY_MIME))
            return format.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
        } finally {
            extractor.release()
            file.delete()
        }
    }

    private fun lastPageSeconds(ogg: ByteArray): Double {
        val page = String(ogg, Charsets.ISO_8859_1).lastIndexOf("OggS")
        return ByteBuffer.wrap(ogg, page + 6, Long.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).long / 48_000.0
    }

    private companion object {
        const val RATE = 16_000
        const val SECONDS = 4
    }
}
