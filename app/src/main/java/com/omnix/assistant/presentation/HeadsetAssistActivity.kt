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
        // Система шлёт голосовую команду гарнитуры без адресата. Интент, нацеленный
        // прямо на OMNIX чужим приложением, — не нажатие кнопки: микрофон не включаем.
        val targeted = intent?.`package` != null && referrer?.host != packageName
        if (targeted) {
            Log.w(TAG, "headset activation ignored: explicit intent from another app")
        } else if (!OmnixVoiceService.activate(this)) {
            Log.w(TAG, "headset activation: voice service did not start")
        }
        finish()
    }

    private companion object {
        const val TAG = "HeadsetAssist"
    }
}
