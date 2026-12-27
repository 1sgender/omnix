package com.omnix.assistant.voice.live

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Подобие речи для проверки звука: слоги с плывущим тоном и формантами, шипящие и паузы между ними. */
internal object SyntheticSpeech {
    const val SAMPLE_RATE = 16_000

    /** [pitch] — высота голоса в герцах; разный [seed] — другие слова. */
    fun voice(seconds: Double, pitch: Double, seed: Int, amplitude: Double = 6_000.0): ShortArray {
        val random = Random(seed)
        val out = DoubleArray((seconds * SAMPLE_RATE).toInt())
        var at = 0
        while (at < out.size) {
            val length = ms(random.nextInt(110, 260))
            val hiss = random.nextInt(4) == 0
            val formants = List(3) { random.nextDouble(300.0 + it * 700, 900.0 + it * 900) }
            val tone = pitch * random.nextDouble(0.85, 1.2)
            val glide = random.nextDouble(-0.15, 0.15)
            var phase = 0.0
            for (i in 0 until minOf(length, out.size - at)) {
                val share = i.toDouble() / length
                phase += 2 * PI * tone * (1 + glide * share) / SAMPLE_RATE
                val sound = if (hiss) random.nextDouble(-0.4, 0.4) else buzz(phase, tone, formants)
                out[at + i] = sound * sin(PI * share)
            }
            at += length + ms(if (random.nextInt(5) == 0) random.nextInt(150, 300) else random.nextInt(20, 90))
        }
        val level = sqrt(out.sumOf { it * it } / out.size)
        return ShortArray(out.size) { (out[it] / level * amplitude / 3).coerceIn(-32_000.0, 32_000.0).toInt().toShort() }
    }

    /** Тот же звук на [samples] позже (меньше нуля — раньше), громкость [gain]. */
    fun later(sound: ShortArray, samples: Int, gain: Double = 1.0): ShortArray =
        ShortArray(sound.size) { i -> ((sound.getOrNull(i - samples) ?: 0) * gain).toInt().toShort() }

    fun noise(size: Int, amplitude: Double, seed: Int): ShortArray {
        val random = Random(seed)
        return ShortArray(size) { (random.nextDouble(-1.0, 1.0) * amplitude).toInt().toShort() }
    }

    fun ms(value: Int): Int = SAMPLE_RATE / 1000 * value

    private fun buzz(phase: Double, tone: Double, formants: List<Double>): Double {
        var sum = 0.0
        var harmonic = 1
        while (harmonic * tone < 3_400) {
            val weight = formants.sumOf { exp(-((harmonic * tone - it) / 180).let { d -> d * d }) } + 0.05
            sum += weight * sin(harmonic * phase)
            harmonic++
        }
        return sum
    }
}
