package com.omnix.assistant.agent.memory.v2.embed

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random
import kotlin.math.sqrt

class SmallVectorTest {
    private val random = Random(7)
    private fun vector() = FloatArray(384) { random.nextGaussian().toFloat() }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        val dot = a.indices.sumOf { (a[it] * b[it]).toDouble() }
        return (dot / sqrt(a.sumOf { (it * it).toDouble() } * b.sumOf { (it * it).toDouble() })).toFloat()
    }

    @Test
    fun `one byte per number keeps the closeness`() {
        repeat(50) {
            val a = vector()
            val b = FloatArray(384) { i -> a[i] + vector()[i] / 2 }
            assertEquals(cosine(a, b), SmallVector.of(a).cosine(b), 0.005f)
        }
        assertEquals(0f, SmallVector.of(FloatArray(384)).cosine(vector()), 0f)
        assertEquals(0f, SmallVector.of(vector()).cosine(FloatArray(10)), 0f)
    }

    @Test
    fun `block survives the way to disk`() {
        val saved = (1..5).associate { "key$it" to SmallVector.of(vector()) }
        val read = VectorBlock.decode(VectorBlock.encode(saved))
        assertEquals(saved.keys, read.keys)
        saved.forEach { (key, value) -> assertArrayEquals(value.values, read.getValue(key).values) }
    }
}
