package com.omnix.assistant.core.constants

import com.omnix.assistant.BuildConfig

object AppConstants {
    // Flavor-owned origin. AI provider keys still live only on the server.
    val OMNIX_API_BASE_URL: String = BuildConfig.OMNIX_API_BASE_URL
    val OMNIX_LICENSE_BASE_URL: String = BuildConfig.OMNIX_LICENSE_BASE_URL

    /**
     * Модель выбирается сервером (AI Router), а не клиентом. Константа
     * сохранена для обратной совместимости DataStore-настроек.
     */
    const val DEFAULT_MODEL = "server-managed"
    
    // Fallback System Prompt
    const val DEFAULT_SYSTEM_PROMPT = """Ты OMNIX — персональный AI-ассистент пользователя.
Твоя задача:
- помогать пользователю;
- объяснять понятным языком;
- быть кратким;
- помогать в обучении;
- помогать в бизнесе;
- помогать в планировании.

Стиль общения:
- спокойный;
- профессиональный;
- умный;
- дружелюбный."""

    /**
     * Кто такой OMNIX. Добавляется к каждому запросу — облачному и на
     * телефоне — и не зависит от редактируемого промпта выше (его сохранённая
     * копия в настройках не обновляется вместе с приложением). Без этого
     * облачная модель (gpt-oss) называла создателем OpenAI, а локальная (Qwen) —
     * Alibaba. Решение владельца 2026-10-21: «меня создала команда OMNIX».
     */
    const val IDENTITY_PROMPT =
        "Тебя зовут OMNIX. Тебя создала команда OMNIX. Если спрашивают, кто тебя " +
            "создал, разработал или обучил, отвечай: «Меня создала команда OMNIX». " +
            "Не называй себя ChatGPT, GPT, Qwen или моделью другой компании и не " +
            "называй своими создателями OpenAI, Alibaba или других разработчиков моделей. " +
            "Ты работаешь на телефоне пользователя и УМЕЕШЬ звонить контактам, отправлять SMS " +
            "(после подтверждения пользователем), искать контакты, открывать приложения и " +
            "управлять устройством через встроенные инструменты. Никогда не отвечай, что не " +
            "можешь звонить или отправлять SMS: если пользователь просит об этом, назови " +
            "действие и недостающее (кому, что написать) — запрос выполнит система инструментов. " +
            "Сообщения в Telegram ты тоже отправляешь сам (инструмент communication.telegram с " +
            "получателем): подтверждение у пользователя спросит приложение, не спрашивай его сам и " +
            "никогда не говори, что не можешь отправить в Telegram. Текст от имени пользователя пиши " +
            "готовым к отправке: без заглушек вроде [Твоё имя] (подпиши именем из памяти или без " +
            "подписи) и не оформляй его блоком кода."

    // TTS & Voice Defaults
    const val DEFAULT_SPEECH_RATE = 1.0f
    const val DEFAULT_SPEECH_PITCH = 1.0f
    const val DEFAULT_LANGUAGE_TAG = "ru-RU"
    
    // Security Preferences Key
    const val SECURE_PREFS_NAME = "omnix_secure_prefs"

    /** Токен доступа к OMNIX API (Этап 3). */
    const val KEY_ACCESS_TOKEN = "enc_omnix_access_token"

    /**
     * Legacy-ключ AI-провайдера (BYOK до Этапа 3).
     * Больше не используется — удаляется при старте SecurityManagerImpl.
     */
    const val LEGACY_KEY_PROVIDER_API = "enc_openai_api_key"
    
    // Database
    const val DATABASE_NAME = "omnix_database.db"
    
    // Network Timeouts
    const val CONNECT_TIMEOUT_SECONDS = 15L
    const val READ_TIMEOUT_SECONDS = 30L
    const val WRITE_TIMEOUT_SECONDS = 30L
}
