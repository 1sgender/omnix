package com.omnix.assistant.presentation

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.omnix.assistant.voice.service.OmnixVoiceService

/**
 * Долгое нажатие на наушник (владелец 2026-12-07). Система открывает «голосовую команду»
 * гарнитуры; если выбран OMNIX, это окно без интерфейса будит ассистента и сразу закрывается.
 * Нужно, когда играет музыка: тогда «Омни» слушает микрофон телефона, а он в кармане.
 */
class HeadsetAssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!OmnixVoiceService.activate(this)) {
            Log.w(TAG, "headset activation: voice service did not start")
        }
        finish()
    }

    private companion object {
        const val TAG = "HeadsetAssist"
    }
}
