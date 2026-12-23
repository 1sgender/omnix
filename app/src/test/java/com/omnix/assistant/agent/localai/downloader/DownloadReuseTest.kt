package com.omnix.assistant.agent.localai.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadReuseTest {

    private val url = "https://example.test/ru-voice.zip"
    private val relPath = "offline-speech/ru-voice.zip"
    private val dir = "/storage/emulated/0/Android/data/app/files/offline-speech"

    private fun item(id: Long, path: String?, from: String = url, waiting: Boolean = false) =
        QueuedDownload(id, from, path, waiting)

    private fun reuse(vararg queued: QueuedDownload, metered: Boolean = false) =
        reuseDownload(queued.toList(), url, relPath, metered)

    @Test
    fun `nothing in the queue means a new download`() {
        assertEquals(DownloadReuse(null, emptyList()), reuse())
    }

    @Test
    fun `a download that survived the restart is picked up`() {
        assertEquals(DownloadReuse(7, emptyList()), reuse(item(7, "$dir/ru-voice.zip")))
    }

    @Test
    fun `numbered copies are cancelled and the original stays`() {
        val found = reuse(
            item(9, "$dir/ru-voice-1.zip"),
            item(7, "$dir/ru-voice.zip"),
            item(11, "$dir/ru-voice-12.zip")
        )
        assertEquals(7L, found.keep)
        assertEquals(listOf(9L, 11L), found.cancel)
    }

    @Test
    fun `a copy alone is not enough because the app waits for the original name`() {
        assertEquals(DownloadReuse(null, listOf(9)), reuse(item(9, "$dir/ru-voice-1.zip")))
    }

    @Test
    fun `other files are left alone`() {
        val found = reuse(
            item(1, "$dir/tk-voice.zip", from = "https://example.test/tk-voice.zip"),
            item(2, "$dir/old-ru-voice.zip", from = "https://example.test/old.zip"),
            item(3, null, from = "https://example.test/other.zip")
        )
        assertEquals(DownloadReuse(null, emptyList()), found)
    }

    @Test
    fun `a download that has not started yet is recognised by its address`() {
        assertEquals(DownloadReuse(4, emptyList()), reuse(item(4, null)))
        assertEquals(DownloadReuse(5, listOf(4)), reuse(item(4, null), item(5, "$dir/ru-voice.zip")))
    }

    @Test
    fun `the same file from the second mirror is picked up too`() {
        assertEquals(7L, reuse(item(7, "$dir/ru-voice.zip", from = "https://mirror.test/a.zip")).keep)
    }

    @Test
    fun `waiting for wifi gives way once mobile data is allowed`() {
        val waiting = item(7, "$dir/ru-voice.zip", waiting = true)
        assertEquals(7L, reuse(waiting).keep)
        val allowed = reuse(waiting, metered = true)
        assertNull(allowed.keep)
        assertEquals(listOf(7L), allowed.cancel)
    }
}
