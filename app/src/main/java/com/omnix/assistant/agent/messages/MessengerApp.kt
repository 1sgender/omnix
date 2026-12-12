package com.omnix.assistant.agent.messages

import androidx.annotation.VisibleForTesting
import java.util.concurrent.ConcurrentHashMap

/**
 * Мессенджеры, чьи уведомления OMNIX читает вслух и на которые отвечает голосом.
 *
 * [aliases] — как приложение называют вслух (ru, tk, en и частые ошибки распознавания);
 * сравниваются с началом слова, поэтому «телеграме», «telegramda» тоже подходят.
 */
enum class MessengerApp(
    val label: String,
    val packages: Set<String>,
    val aliases: List<String>
) {
    TELEGRAM(
        "Telegram",
        setOf(
            "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.messenger.beta",
            "org.thunderdog.challegram", "org.telegram.plus", "nekox.messenger"
        ),
        listOf("телеграм", "телега", "тг", "telegram", "telegam", "teleg")
    ),
    WHATSAPP(
        "WhatsApp",
        setOf("com.whatsapp", "com.whatsapp.w4b"),
        listOf("ватсап", "вотсап", "вацап", "уатсап", "whatsapp", "whatsap", "watsap", "wotsap", "vatsap")
    ),
    IMO(
        "imo",
        setOf("com.imo.android.imoim", "com.imo.android.imous"),
        listOf("имо", "imo")
    ),
    INSTAGRAM(
        "Instagram",
        setOf("com.instagram.android"),
        listOf("инстаграм", "инста", "директ", "instagram", "insta", "direct")
    ),
    VIBER(
        "Viber",
        setOf("com.viber.voip"),
        listOf("вайбер", "viber")
    ),
    SMS(
        "SMS",
        setOf(
            "com.google.android.apps.messaging", "com.samsung.android.messaging",
            "com.android.mms", "com.android.messaging"
        ),
        listOf("смс", "эсэмэс", "sms")
    ),
    GMAIL(
        "Gmail",
        setOf("com.google.android.gm"),
        // «почт» нельзя: «почти» тоже начинается так.
        listOf("почта", "почте", "почту", "почты", "письм", "gmail", "джимейл", "имейл", "email", "mail")
    );

    companion object {
        private val byPackage: Map<String, MessengerApp> =
            entries.flatMap { app -> app.packages.map { it to app } }.toMap()

        /** Инструментальные тесты: уведомление самого OMNIX считается сообщением мессенджера. */
        @VisibleForTesting
        internal val testPackages: MutableMap<String, MessengerApp> = ConcurrentHashMap()

        fun fromPackage(packageName: String): MessengerApp? = byPackage[packageName] ?: testPackages[packageName]

        /** Мессенджер, названный во фразе («что в ватсапе?»), или null. */
        fun fromSpoken(text: String): MessengerApp? {
            val words = text.lowercase().split(WORD_SPLIT).filter { it.isNotEmpty() }
            return entries.firstOrNull { app ->
                words.any { word -> app.aliases.any { alias -> matchesAlias(word, alias) } }
            }
        }

        /** Короткие псевдонимы («тг», «имо», «hat») — только целым словом, длинные — началом слова. */
        private fun matchesAlias(word: String, alias: String): Boolean =
            if (alias.length <= 3) word == alias else word.startsWith(alias)

        private val WORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")
    }
}
