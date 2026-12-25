package com.omnix.assistant.agent.apps

import com.omnix.assistant.agent.fast.VoiceAppCommand
import java.net.URLEncoder

/**
 * «Открой ютуб и найди котиков»: у YouTube и Chrome есть ссылка на страницу поиска, поэтому нажимать
 * кнопки в чужом приложении и спрашивать на это разрешение незачем, а новый вид приложения ничего не
 * ломает (аудит 24.12: YouTube открывался, а поиск ждал подтверждения в чате).
 */
internal object AppSearch {

    /** [pick] — какой по счёту результат сразу открыть; null — только показать найденное. */
    data class Request(val app: String, val query: String, val pick: Int? = null)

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

    /** «… и включи первое видео» */
    private val THEN_PICK = Regex(
        "^(.+?)\\s*,?\\s+(?:и\\s+|and\\s+)?(?:включи|открой|запусти|поставь|нажми(?:\\s+на)?|play|open)\\s+(?:там\\s+|the\\s+)?" +
            "(сам\\p{L}+\\s+перв|перв|втор|трет|first|second|third)\\p{L}*(?:\\s+(?:видео|ролик|видос\\p{L}*|результат|попавш\\p{L}*|video|one|result))?$"
    )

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
        if (VoiceAppCommand.mentionsYoutube(app)) {
            val pick = THEN_PICK.find(said) ?: return Request("youtube", said)
            return Request("youtube", pick.groupValues[1].trim(), numberOf(pick.groupValues[2]))
        }
        return if ("хром" in app || "chrome" in app) Request("chrome", said) else null
    }

    private fun numberOf(ordinal: String): Int = when {
        ordinal.startsWith("втор") || ordinal == "second" -> 2
        ordinal.startsWith("трет") || ordinal == "third" -> 3
        else -> 1
    }
}
