package com.omnix.assistant.core.network.road

import java.util.Base64

/** Ссылка VPN: подписка, где список серверов меняется сам, или сами серверы. */
sealed interface RoadLink {

    class Subscription(val url: String) : RoadLink

    class Servers(val links: List<String>) : RoadLink

    companion object {
        private const val MAX_SERVERS = 32
        private const val MAX_LINK = 8 * 1024
        private val SECURE = Regex("[?&]security=(tls|reality)(&|$)")

        /** Что человек вставил; null — это не ссылка VPN. */
        fun parse(text: String): RoadLink? {
            val servers = servers(text)
            if (servers.isNotEmpty()) return Servers(servers)
            val url = text.split(Regex("\\s+")).firstOrNull { it.startsWith("https://") } ?: return null
            return Subscription(url).takeIf { url.length in "https://a.b".length..MAX_LINK }
        }

        /**
         * Серверы из подписки: по одному в строке, обычно всё вместе в base64. Без шифрования сервер
         * не берётся: так в подписках помечают строки-объявления.
         */
        fun servers(body: String): List<String> {
            val text = if ("://" in body) body else decoded(body)
            return text.lineSequence()
                .map { it.trim().substringBefore('#') }
                .filter { it.startsWith("vless://") && it.length <= MAX_LINK && SECURE.containsMatchIn(it) }
                .distinct()
                .take(MAX_SERVERS)
                .toList()
        }

        private fun decoded(body: String): String = try {
            String(Base64.getMimeDecoder().decode(body.replace('-', '+').replace('_', '/')), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            ""
        }
    }
}
