package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.tools.accessibility.UiClickTool
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStep
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStepsTool
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Простые действия на экране, которым ИИ не нужен: «нажми на войти», «листай вниз», «вернись назад»,
 * «введи в поиске смешные коты». Одно «назад» здесь не ловим: так просят прошлую песню.
 */
internal object ScreenVoiceCommand {

    data class Request(val call: ToolCall, val reply: String)

    private val CLICK = Regex("^(?:нажми|кликни|тапни)(?:\\s+(?:на|по))?\\s+(.+)$")
    private val DOWN = Regex("(?:прокрути|листай|пролистай|полистай)\\s+вниз|вниз страницу|^скролл вниз$")
    private val UP = Regex("(?:прокрути|листай|пролистай|полистай)\\s+вверх|вверх страницу|^скролл вверх$")
    private val SEARCH = Regex("^(?:введи|напиши|набери|вбей)\\s+в\\s+(?:строк\\p{L}*\\s+)?поиск\\p{L}*\\s+(.+)$")

    private val BACK = setOf("вернись", "вернись назад", "иди назад", "шаг назад", "go back", "yza gaýt", "yza dolan")
    private val HOME = setOf(
        "на главный экран", "выйди на главный экран", "вернись на главный экран", "сверни приложение", "сверни все", "go home"
    )
    private val RECENTS = setOf("недавние приложения", "покажи недавние приложения", "открой недавние приложения", "recent apps")

    /** [q] — строчными буквами и без знаков в конце; null — это не действие на экране. */
    fun parse(q: String): Request? {
        CLICK.find(q)?.let { return click(it.groupValues[1].trim()) }
        SEARCH.find(q)?.let { return search(it.groupValues[1].trim()) }
        return when {
            DOWN.containsMatchIn(q) -> one("scroll_down", "Листаю вниз.")
            UP.containsMatchIn(q) -> one("scroll_up", "Листаю вверх.")
            q in BACK -> one("back", "Назад.")
            q in HOME -> one("home", "На главный экран.")
            q in RECENTS -> one("recents", "Недавние приложения.")
            else -> null
        }
    }

    /** «Открой ютуб, найди котов и включи первое». */
    fun openFindAndPick(app: String, query: String, number: Int): ToolCall = ToolCall(
        toolId = ScreenStepsTool.TOOL_ID,
        arguments = buildJsonObject {
            putJsonArray("steps") {
                add(buildJsonObject { put("open", app); put("search", query) })
                add(buildJsonObject { put("pick", number) })
            }
        }
    )

    private fun click(target: String) = Request(
        ToolCall(UiClickTool.TOOL_ID, buildJsonObject { put("action", "click"); put("target_text", target.removePrefix("кнопку ")) }),
        "Нажимаю «${target.removePrefix("кнопку ")}»."
    )

    private fun search(query: String) = Request(
        ToolCall(
            ScreenStepsTool.TOOL_ID,
            buildJsonObject {
                putJsonArray("steps") {
                    add(
                        buildJsonObject {
                            put("type", query)
                            put("into", buildJsonArray { ScreenStep.SEARCH_LABELS.forEach { add(it) } })
                        }
                    )
                    add(buildJsonObject { put("enter", true) })
                }
            }
        ),
        "Ищу."
    )

    private fun one(action: String, reply: String) =
        Request(ToolCall(UiClickTool.TOOL_ID, buildJsonObject { put("action", action) }), reply)
}
