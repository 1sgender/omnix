package com.omnix.assistant.voice.wakeword.personal

import com.omnix.assistant.voice.wakeword.OwnerWakeModel
import com.omnix.assistant.voice.wakeword.WakeWordConfig
import com.omnix.assistant.voice.wakeword.phrase.WakeEngineKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** Тренировка оценивает попытки той же моделью «Омни», что слушает в фоне. */
class WakeTrainerTest {

    @Test
    fun `owner engine trains with the owner model`() {
        assertEquals(OwnerWakeModel.ASSET, WakeTrainer.modelAssetFor(WakeEngineKind.OWNER))
    }

    @Test
    fun `other engines train with the legacy model`() {
        val legacy = WakeWordConfig().modelAssetPath
        assertEquals(legacy, WakeTrainer.modelAssetFor(WakeEngineKind.LEGACY_OMNI))
        assertEquals(legacy, WakeTrainer.modelAssetFor(WakeEngineKind.TWO_STAGE))
        assertEquals(legacy, WakeTrainer.modelAssetFor(WakeEngineKind.PHRASE))
    }

    @Test
    fun `an attempt counts only when the detector half-recognises the word`() {
        assertEquals(WakeTrainer.FIRE_SCORE, WakeTrainer.ACCEPT_SCORE, 0f)
    }
}
