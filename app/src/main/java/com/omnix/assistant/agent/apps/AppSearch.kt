package com.omnix.assistant.agent.apps

import com.omnix.assistant.agent.fast.VoiceAppCommand
import java.net.URLEncoder

/**
 * «Открой ютуб и найди котиков»: у YouTube и Chrome есть ссылка на страницу поиска, поэтому нажимать
 * кнопки в чужом приложении и спрашивать на это разрешение незачем, а новый вид приложения ничего не
 * ломает (аудит 24.12: YouTube открывался, а поиск ждал подтверждения в чате).
 */
internal object AppSearch {

    data class Request(val app: String, val query: String)

    private val LINKS = mapOf(
        "com.google.android.youtube" to "https://www.youtube.com/results?search_query=",
        "com.android.chrome" to "https://www.google.com/search?q="
    )

    private const val APP = "((?:приложени\\p{L}*\\s+)?(?:ют\\p{L}*|ю\\s?т[уюь]\\p{L}*|you\\s?tube\\p{L}*|хром\\p{L}*|chrome))"
    private const val FIND = "(?:найди|поищи|ищи|найти|покажи|search(?:\\s+for)?|find|look\\s+for)"

    /** «открой ютуб и найди котиков» */
    private val OPEN_AND_FIND =
        Regex("^(?:открой|открыть|запусти|включи|зайди\\s+(?:в|на)|open)\\s+$APP\\s*,?\\s+(?:и\\s+|and\\s+)?(?:там\\s+)?$FIND\\s+(?:там\\s+|мне\\s+)?(.+)$")

    /** «найди на ютубе котиков» */
    private val FIND_IN_APP = Regex("^(?:$FIND|включи|открой)\\s+(?:мне\\s+)?(?:в|во|на|on|in)\\s+$APP\\s+(.+)$")

    /** «найди котиков на ютубе» */
    private val FIND_THEN_APP = Regex("^(?:$FIND|включи)\\s+(?:мне\\s+)?(.+?)\\s+(?:в|на|on|in)\\s+$APP$")

    /** Просьба найти что-то в приложении со ссылкой на поиск; [q] — строчными буквами. */
    fun parse(q: String): Request? {
        (OPEN_AND_FIND.find(q) ?: FIND_IN_APP.find(q))?.let { return request(it.groupValues[1], it.groupValues[2]) }
        return FIND_THEN_APP.find(q)?.let { request(it.groupValues[2], it.groupValues[1]) }
    }

    /** Ссылка на поиск [query] в приложении; null — в нём так искать нельзя. */
    fun link(packageName: String, query: String): String? =
        LINKS[packageName]?.let { it + URLEncoder.encode(query, "UTF-8") }

    private fun request(app: String, query: String): Request? {
        val said = query.trim().takeIf { it.isNotEmpty() } ?: return null
        return Request(if (VoiceAppCommand.mentionsYoutube(app)) "youtube" else if ("хром" in app || "chrome" in app) "chrome" else return null, said)
    }
}
