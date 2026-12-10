package com.omnix.assistant.voice.wakeword

import android.content.Context
import android.content.pm.PackageManager
import com.omnix.assistant.data.preferences.SettingsDataStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A6-5: выключатель «Омни» и ползунок чувствительности действуют сразу. Каждый запуск
 * цикла без разрешения на микрофон кончается ошибкой PermissionDenied — по ним и считаем
 * запуски, не трогая AudioRecord и ONNX.
 */
class NeuralWakeWordEngineConfigWatchTest {

    private val config = MutableStateFlow(WakeWordConfig())

    private fun engine(): NeuralWakeWordEngine {
        val context = mockk<Context>()
        every { context.checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_DENIED
        val settings = mockk<SettingsDataStore>()
        every { settings.wakeWordConfig } returns config
        return NeuralWakeWordEngine(context, settings, mockk(relaxed = true), mockk(relaxed = true))
    }

    @Test
    fun `settings change relaunches requested listening, but not after stop`() = runBlocking {
        val engine = engine()
        withTimeout(TIMEOUT_MS) { config.subscriptionCount.first { it > 0 } }
        val runs = Channel<WakeWordEngineError>(Channel.UNLIMITED)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            engine.errors.collect { runs.send(it) }
        }

        engine.start()
        assertEquals(WakeWordEngineError.PermissionDenied, withTimeout(TIMEOUT_MS) { runs.receive() })

        // Выключили «Омни»: цикл перезапускается и сразу читает новый конфиг.
        config.value = config.value.copy(enabled = false)
        assertEquals(WakeWordEngineError.PermissionDenied, withTimeout(TIMEOUT_MS) { runs.receive() })

        // Оркестратор остановил прослушивание (STT): смена настроек его не поднимает.
        engine.stop()
        config.value = config.value.copy(enabled = true)
        assertNull(withTimeoutOrNull(QUIET_MS) { runs.receive() })

        collector.cancel()
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val QUIET_MS = 500L
    }
}
