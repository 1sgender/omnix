package com.omnix.assistant.agent.localai.downloader

import androidx.work.WorkInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkModelDownloaderTest {

    private val dir = "/storage/emulated/0/Android/data/app/files/offline-speech"

    private fun found(vararg queued: QueuedDownload) = oldSystemDownloads(queued.toList(), "offline-speech/ru-voice.zip")

    @Test
    fun `the same file and its numbered copies are dropped`() {
        val ids = found(
            QueuedDownload(7, "https://a.test/ru-voice.zip", "$dir/ru-voice.zip"),
            QueuedDownload(9, "https://b.test/models/ru-voice.zip", "$dir/ru-voice-12.zip"),
            QueuedDownload(11, "https://b.test/models/ru-voice.zip", null)
        )
        assertEquals(listOf(7L, 9L, 11L), ids)
    }

    @Test
    fun `other files and the update of OMNIX stay`() {
        val ids = found(
            QueuedDownload(1, "https://a.test/tk-voice.zip", "$dir/tk-voice.zip"),
            QueuedDownload(2, "https://a.test/ru-voice-new.zip", "$dir/ru-voice-new.zip"),
            QueuedDownload(3, "https://a.test/OMNIX-staging.916.apk", null),
            QueuedDownload(4, "https://a.test/ru-voice.zip", "/data/other/ru-voice.zip")
        )
        assertEquals(emptyList<Long>(), ids)
    }

    @Test
    fun `an id belongs to the file and never looks like a system one`() {
        val id = WorkModelDownloader.idOf("offline-speech/ru-voice.zip")
        assertEquals(id, WorkModelDownloader.idOf("offline-speech\\ru-voice.zip"))
        assertNotEquals(id, WorkModelDownloader.idOf("offline-speech/tk-voice.zip"))
        assertTrue(id > Int.MAX_VALUE)
    }

    @Test
    fun `a download goes on until the person decides otherwise`() {
        fun alone(running: Boolean, anyNetwork: Boolean, asked: Boolean?) =
            WorkModelDownloader.isLeftAlone(running, anyNetwork, asked)

        assertTrue(alone(running = true, anyNetwork = false, asked = null))
        assertTrue(alone(running = false, anyNetwork = true, asked = null))
        assertTrue(alone(running = true, anyNetwork = true, asked = true))
        assertFalse("разрешили мобильную сеть", alone(running = true, anyNetwork = false, asked = true))
        assertFalse("запретили мобильную сеть", alone(running = true, anyNetwork = true, asked = false))
        assertFalse("ждала — начинаем сразу", alone(running = false, anyNetwork = false, asked = false))
    }

    @Test
    fun `a short pause is not called a lost connection`() {
        val waiting = WaitingForNetwork()
        repeat(3) { assertFalse(waiting.after(ModelDownloadStatus.PAUSED)) }
        assertTrue(waiting.after(ModelDownloadStatus.PAUSED))
        assertFalse(waiting.after(ModelDownloadStatus.RUNNING))
        assertFalse(waiting.after(ModelDownloadStatus.PAUSED))
    }

    @Test
    fun `waiting for the network is a pause, not a failure`() {
        assertEquals(ModelDownloadStatus.PAUSED, WorkModelDownloader.statusOf(WorkInfo.State.ENQUEUED))
        assertEquals(ModelDownloadStatus.RUNNING, WorkModelDownloader.statusOf(WorkInfo.State.RUNNING))
        assertNull(WorkModelDownloader.statusOf(WorkInfo.State.CANCELLED))
    }
}
