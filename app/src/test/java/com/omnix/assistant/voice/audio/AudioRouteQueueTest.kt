package com.omnix.assistant.voice.audio

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Переключение звука не держит поток экрана (S24, 26.12: 1,2 с остановки при нажатии на логотип). */
class AudioRouteQueueTest {

    private val executor = Executors.newSingleThreadExecutor()
    private val applied = Collections.synchronizedList(mutableListOf<String>())

    private fun queue(main: Boolean, waitMs: Long = 2_000L) = AudioRouteQueue(
        post = { change ->
            try {
                executor.execute(change)
                true
            } catch (_: RejectedExecutionException) {
                false
            }
        },
        onQueueThread = { false },
        onMainThread = { main },
        waitMs = waitMs
    )

    /** Android «перестраивает звук», пока не отпустим. */
    private fun busyAudio(): CountDownLatch {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        executor.execute {
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        return release
    }

    private fun drain() {
        val done = CountDownLatch(1)
        executor.execute { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @After
    fun tearDown() {
        executor.shutdownNow()
    }

    @Test
    fun `the screen thread returns while the sound is still switching`() {
        val release = busyAudio()
        queue(main = true).switch { applied += "earbud" }
        assertTrue("переключение ещё не началось", applied.isEmpty())
        release.countDown()
        drain()
        assertEquals(listOf("earbud"), applied)
    }

    @Test
    fun `only the last request is applied`() {
        val release = busyAudio()
        val routes = queue(main = true)
        routes.switch { applied += "earbud" }
        routes.switch { applied += "speaker" }
        routes.switch { applied += "earbud again" }
        release.countDown()
        drain()
        assertEquals(listOf("earbud again"), applied)
    }

    @Test
    fun `a background thread continues after its switch is done`() {
        val release = busyAudio()
        val routes = queue(main = false)
        val seen = Collections.synchronizedList(mutableListOf<String>())
        val worker = thread {
            routes.switch { applied += "earbud" }
            seen += applied
        }
        worker.join(200)
        assertTrue("фоновый поток ждёт переключения", worker.isAlive)
        release.countDown()
        worker.join(5_000)
        assertEquals(listOf("earbud"), seen)
    }

    @Test
    fun `a stuck sound system does not hold the background thread forever`() {
        val release = busyAudio()
        val worker = thread { queue(main = false, waitMs = 100L).switch { applied += "earbud" } }
        worker.join(5_000)
        assertFalse(worker.isAlive)
        assertTrue(applied.isEmpty())
        release.countDown()
    }

    @Test
    fun `a stopped sound thread is not waited for`() {
        executor.shutdown()
        queue(main = false, waitMs = 60_000L).switch { applied += "earbud" }
        assertTrue(applied.isEmpty())
    }

    /** Отключились часы, пока ждёт просьба «звук в наушник»: наушник всё равно включится. */
    @Test
    fun `a switch asked from the sound thread runs at once and keeps the waiting one`() {
        val waiting = mutableListOf<() -> Unit>()
        var soundThread = false
        val routes = AudioRouteQueue(
            post = { waiting.add(it) },
            onQueueThread = { soundThread },
            onMainThread = { true }
        )
        routes.switch { applied += "earbud" }
        soundThread = true
        routes.switch { applied += "speaker" }
        assertEquals(listOf("speaker"), applied)
        waiting.forEach { it() }
        assertEquals(listOf("speaker", "earbud"), applied)
    }
}
