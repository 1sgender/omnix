package com.omnix.assistant.presentation.settings

import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.voice.offline.OfflinePack
import com.omnix.assistant.voice.offline.OfflineSpeechModelStore
import com.omnix.assistant.voice.offline.OfflineSpeechModels
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test

/** «Скачать» в строке модели слушается «Только по Wi-Fi», как «Скачать всё». */
class OfflineSpeechViewModelTest {

    private val store = mockk<OfflineSpeechModelStore>(relaxed = true)
    private val viewModel = OfflineSpeechViewModel(
        store = store,
        pack = mockk<OfflinePack>(relaxed = true),
        localModel = mockk<LocalModelManager>(relaxed = true)
    )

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
}
