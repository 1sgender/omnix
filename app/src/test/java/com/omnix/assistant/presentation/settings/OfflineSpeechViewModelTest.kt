package com.omnix.assistant.presentation.settings

import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.core.admin.AdminModelStore
import com.omnix.assistant.voice.offline.OfflinePack
import com.omnix.assistant.voice.offline.OfflineSpeechModelStore
import com.omnix.assistant.voice.offline.OfflineSpeechModels
import com.omnix.assistant.testing.MainDispatcherRule
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** «Скачать» в строке модели слушается «Только по Wi-Fi», как «Скачать всё». */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineSpeechViewModelTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    private val pack = mockk<OfflinePack>(relaxed = true)
    private val localModel = mockk<LocalModelManager>(relaxed = true)
    private val store = mockk<OfflineSpeechModelStore>(relaxed = true)
    /** Создаётся внутри теста: ей нужен главный диспетчер, а правило подменяет его только к запуску. */
    private val viewModel by lazy {
        OfflineSpeechViewModel(
            store = store,
            pack = pack,
            localModel = localModel,
            adminModels = mockk<AdminModelStore>(relaxed = true)
        )
    }

    @Test
    fun `row download with wifi only does not use mobile data`() {
        viewModel.download(OfflineSpeechModels.TK_VOICE, overMetered = false)

        verify { store.download(OfflineSpeechModels.TK_VOICE, false) }
    }

    @Test
    fun `row download without wifi only may use mobile data`() {
        viewModel.download(OfflineSpeechModels.RU_ASR, overMetered = true)

        verify { store.download(OfflineSpeechModels.RU_ASR, true) }
    }

    @Test
    fun `broken model is deleted before it is downloaded again`() = runTest(mainDispatcher.dispatcher) {
        viewModel.redownloadLocal(overMetered = false)
        advanceUntilIdle()

        // Иначе загрузка нашла бы на месте тот же битый файл.
        coVerifyOrder {
            localModel.deleteModel()
            pack.downloadLocal(false)
        }
    }

    @Test
    fun `answer model download can be cancelled`() {
        viewModel.cancelLocal()

        verify { localModel.cancelDownload() }
    }
}
