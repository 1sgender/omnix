package com.omnix.assistant.agent.tools.media

import android.content.Context
import android.media.AudioManager
import com.omnix.assistant.R
import com.omnix.assistant.agent.media.hinlen.HinlenClient
import com.omnix.assistant.agent.media.hinlen.HinlenPlayer
import com.omnix.assistant.agent.media.hinlen.HlPlayResult
import com.omnix.assistant.agent.media.hinlen.HlResult
import com.omnix.assistant.agent.media.hinlen.HlTrack
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Включи музыку», когда плеер OMNIX молчит: играет топ Hiňlen, а не системная клавиша чужому плееру. */
class MediaControlToolTest {

    private val track = HlTrack(
        id = 1L,
        title = "Barsam bolýamy",
        artists = listOf("Jelil"),
        durationMs = null,
        path = "/uploads/track/x/",
        coverUrl = null
    )

    private val audio = mockk<AudioManager>(relaxed = true)
    private val context = mockk<Context>(relaxed = true).also { ctx ->
        every { ctx.getSystemService(Context.AUDIO_SERVICE) } returns audio
        every { ctx.getString(R.string.music_now_playing, *anyVararg()) } returns "PLAYING"
        every { ctx.getString(R.string.music_unavailable) } returns "UNAVAILABLE"
    }
    private val client = mockk<HinlenClient>()
    private val player = mockk<HinlenPlayer>(relaxed = true)
    private val tool = MediaControlTool(context, client, player)

    private fun control(action: String) = runBlocking { tool.execute(buildJsonObject { put("action", action) }) }

    @Test
    fun `play without active OMNIX player starts the Hinlen top`() {
        every { player.isActive } returns false
        coEvery { client.top() } returns HlResult.Ok(listOf(track))
        coEvery { player.play(listOf(track)) } returns HlPlayResult.Started(track)

        val result = control("play")

        assertTrue(result.isSuccess)
        assertEquals("PLAYING", result.summary)
        coVerify(exactly = 1) { player.play(listOf(track)) }
    }

    @Test
    fun `play reports Hinlen unavailable honestly instead of a fake success`() {
        every { player.isActive } returns false
        coEvery { client.top() } returns HlResult.Unavailable

        val result = control("play")

        assertFalse(result.isSuccess)
        assertEquals("UNAVAILABLE", result.summary)
        coVerify(exactly = 0) { player.play(any()) }
    }

    @Test
    fun `play with active OMNIX player resumes it without a new search`() {
        every { player.isActive } returns true
        coEvery { player.resume() } returns true

        val result = control("play")

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { player.resume() }
        coVerify(exactly = 0) { client.top() }
    }

    @Test
    fun `next after the music was stopped continues the remembered queue`() {
        every { player.isActive } returns false
        every { player.canRestore } returns true
        coEvery { player.restore(1) } returns HlPlayResult.Started(track)

        val result = control("next")

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { player.restore(1) }
        coVerify(exactly = 0) { audio.dispatchMediaKeyEvent(any()) }
    }
}
