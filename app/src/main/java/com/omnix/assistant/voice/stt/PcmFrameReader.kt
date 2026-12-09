package com.omnix.assistant.voice.stt

import java.io.IOException
import java.io.InputStream

/**
 * Кадры звука (PCM 16 бит, моно, little-endian) из потока — канала, в который перебивание
 * ([com.omnix.assistant.voice.live.PcmPipeFeeder]) пишет звук своего микрофона. Нужен, чтобы
 * фразу, которой перебили OMNIX, слушал тот же распознаватель, что и обычную команду (туркменский
 * на телефоне), а не распознаватель Android по-русски.
 */
internal class PcmFrameReader(private val input: InputStream) {

    private var bytes = ByteArray(0)

    /**
     * Заполняет [frame] целиком (канал отдаёт байты кусками, кадр может прийти в два чтения).
     * @return сколько отсчётов прочитано; -1 — канал закрыт и звука больше не будет.
     */
    fun read(frame: ShortArray): Int {
        val want = frame.size * 2
        if (bytes.size != want) bytes = ByteArray(want)
        var filled = 0
        while (filled < want) {
            val n = try {
                input.read(bytes, filled, want - filled)
            } catch (e: IOException) {
                -1
            }
            if (n <= 0) break
            filled += n
        }
        val samples = filled / 2
        if (samples == 0) return -1
        for (i in 0 until samples) {
            val lo = bytes[2 * i].toInt() and 0xFF
            val hi = bytes[2 * i + 1].toInt()
            frame[i] = ((hi shl 8) or lo).toShort()
        }
        return samples
    }
}
