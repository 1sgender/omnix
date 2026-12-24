package com.omnix.assistant.agent.memory.v2.embed

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Вектор в одном байте на число вместо четырёх: год разговоров занимает мегабайты, а не десятки. */
class SmallVector(val values: ByteArray) {
    private val length: Float = sqrt(values.sumOf { (it * it).toDouble() }).toFloat()

    fun cosine(other: FloatArray): Float {
        if (other.size != values.size || length == 0f) return 0f
        var dot = 0f
        var square = 0f
        for (i in values.indices) {
            dot += values[i] * other[i]
            square += other[i] * other[i]
        }
        return if (square == 0f) 0f else dot / (length * sqrt(square))
    }

    companion object {
        /** 128 бит отпечатка: совпадение у разных фраз невозможно на практике. */
        const val KEY_CHARS = 32
        private const val TOP = 127f

        fun of(vector: FloatArray): SmallVector {
            val largest = vector.maxOfOrNull { abs(it) }?.takeIf { it > 0f } ?: return SmallVector(ByteArray(vector.size))
            return SmallVector(ByteArray(vector.size) { (vector[it] / largest * TOP).roundToInt().toByte() })
        }
    }
}

/** Пачка векторов одним куском байтов — он шифруется целиком. */
object VectorBlock {
    fun encode(vectors: Map<String, SmallVector>): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { out ->
            out.writeInt(vectors.size)
            for ((key, vector) in vectors) {
                out.writeUTF(key)
                out.writeShort(vector.values.size)
                out.write(vector.values)
            }
        }
    }.toByteArray()

    fun decode(block: ByteArray): Map<String, SmallVector> = DataInputStream(ByteArrayInputStream(block)).use { input ->
        (0 until input.readInt()).associate {
            val key = input.readUTF()
            key to SmallVector(ByteArray(input.readUnsignedShort()).also { values -> input.readFully(values) })
        }
    }
}
