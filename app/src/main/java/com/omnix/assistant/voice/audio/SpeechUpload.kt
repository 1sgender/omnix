package com.omnix.assistant.voice.audio

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import android.util.Log
import com.omnix.assistant.voice.conversation.PcmWav
import java.io.File
import java.nio.ByteOrder

/**
 * Фраза для распознавания на сервере. Несжатый звук через VPN шёл до 27 секунд (замер 17.12),
 * поэтому фраза сжимается в Opus: те же слова занимают примерно в десять раз меньше.
 */
object SpeechUpload {
    private const val TAG = "SpeechUpload"
    private const val BIT_RATE = 24_000
    private const val STEP_TIMEOUT_US = 10_000L
    private const val ENCODE_TIMEOUT_MS = 5_000L
    private const val MICROS = 1_000_000L

    /** Opus в Ogg, а если телефон не умеет — WAV. Вызывать не на главном потоке. */
    fun encode(samples: ShortArray, sampleRate: Int, cacheDir: File): ByteArray = try {
        opus(samples, sampleRate, cacheDir)
    } catch (e: Exception) {
        Log.w(TAG, "opus unavailable, sending wav: ${e.javaClass.simpleName}")
        PcmWav.encode(samples, sampleRate)
    }

    private fun opus(samples: ShortArray, sampleRate: Int, cacheDir: File): ByteArray {
        val file = File.createTempFile("phrase", ".ogg", cacheDir)
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, sampleRate, 1)
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            pump(codec, muxer, samples, sampleRate)
            muxer.stop()
            return file.readBytes()
        } finally {
            runCatching { codec?.release() }
            runCatching { muxer?.release() }
            // Голос собеседника на телефоне не остаётся.
            file.delete()
        }
    }

    private fun pump(codec: MediaCodec, muxer: MediaMuxer, samples: ShortArray, sampleRate: Int) {
        val info = MediaCodec.BufferInfo()
        val deadline = SystemClock.elapsedRealtime() + ENCODE_TIMEOUT_MS
        var sent = 0
        var track = -1
        while (SystemClock.elapsedRealtime() < deadline) {
            if (sent < samples.size) sent += feed(codec, samples, sent, sampleRate)
            val index = codec.dequeueOutputBuffer(info, STEP_TIMEOUT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            }
            if (index < 0) continue
            val header = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            val buffer = codec.getOutputBuffer(index)
            if (buffer != null && info.size > 0 && !header) muxer.writeSampleData(track, buffer, info)
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
        error("encoder timed out")
    }

    /** Сколько отсчётов принял кодировщик. */
    private fun feed(codec: MediaCodec, samples: ShortArray, from: Int, sampleRate: Int): Int {
        val index = codec.dequeueInputBuffer(STEP_TIMEOUT_US)
        val buffer = if (index >= 0) codec.getInputBuffer(index) else null
        if (buffer == null) return 0
        buffer.clear()
        val count = minOf(buffer.remaining() / Short.SIZE_BYTES, samples.size - from)
        buffer.order(ByteOrder.nativeOrder()).asShortBuffer().put(samples, from, count)
        val last = from + count == samples.size
        val flags = if (last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
        codec.queueInputBuffer(index, 0, count * Short.SIZE_BYTES, from * MICROS / sampleRate, flags)
        return count
    }
}
