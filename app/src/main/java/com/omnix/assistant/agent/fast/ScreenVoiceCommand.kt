package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.tools.accessibility.UiClickTool
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStep
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStepsTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

    private val FIND = Regex("^(?:найди|поищи)\\s+(.+)$")
    private val JOINT = Regex("\\s*,\\s*(?:(?:а|и|потом|затем)\\s+)*|\\s+(?:(?:а|и)\\s+)?(?:и|потом|затем)\\s+")
    private val POLITE = setOf("пожалуйста", "давай", "ну")

    /** [q] — строчными буквами и без знаков в конце; null — это не действие на экране. */
    fun parse(q: String): Request? {
        CLICK.find(q)?.let { return click(it.groupValues[1].trim()) }
        SEARCH.find(q)?.let { return search(it.groupValues[1].trim()) }
        // «Открой письмо и листай вниз» — не одно «листай»: половину просьбы выполнять нельзя.
        val whole = partsOf(q).size < 2
        return when {
            whole && DOWN.containsMatchIn(q) -> one("scroll_down", "Листаю вниз.")
            whole && UP.containsMatchIn(q) -> one("scroll_up", "Листаю вверх.")
            q in BACK -> one("back", "Назад.")
            q in HOME -> one("home", "На главный экран.")
            q in RECENTS -> one("recents", "Недавние приложения.")
            else -> null
        }
    }

    /**
     * «Открой настройки, листай вниз и вернись назад» — все шаги одной командой, без ИИ и без сети.
     * Понятна должна быть каждая часть, иначе null: фразу целиком разберёт ИИ.
     *
     * @param appOf какое приложение открывает часть фразы; null — никакое.
     */
    fun chain(q: String, appOf: (String) -> String?): Request? {
        val parts = partsOf(q)
        if (parts.size < 2) return null
        val steps = mutableListOf<JsonObject>()
        for (part in parts) {
            val app = appOf(part)
            val query = FIND.find(part)?.groupValues?.get(1)?.trim()
            val last = steps.lastOrNull()
            when {
                app != null -> steps += buildJsonObject { put("open", app) }
                query != null && last != null && "open" in last && "search" !in last ->
                    steps[steps.lastIndex] = JsonObject(last + ("search" to JsonPrimitive(query)))
                else -> steps += stepsOf(parse(part)?.call ?: return null) ?: return null
            }
        }
        // Одни запуски приложений — не действия на экране: их разбирают другие правила.
        if (steps.all { "open" in it } || steps.size > ScreenStep.MAX_STEPS) return null
        return Request(ToolCall(ScreenStepsTool.TOOL_ID, buildJsonObject { put("steps", JsonArray(steps)) }), "Делаю.")
    }

    private fun partsOf(q: String): List<String> = q.split(JOINT).map { it.trim() }.filter { it.isNotEmpty() && it !in POLITE }

    /** Одно действие из [parse] — теми же словами, какими шаги описывает ИИ. */
    private fun stepsOf(call: ToolCall): List<JsonObject>? {
        if (call.toolId == ScreenStepsTool.TOOL_ID) return (call.arguments["steps"] as? JsonArray)?.map { it.jsonObject }
        val step = when (call.arguments["action"]?.jsonPrimitive?.contentOrNull) {
            "click" -> buildJsonObject { put("tap", call.arguments.getValue("target_text")) }
            "scroll_down" -> buildJsonObject { put("scroll", "down") }
            "scroll_up" -> buildJsonObject { put("scroll", "up") }
            "back" -> buildJsonObject { put("back", true) }
            "home" -> buildJsonObject { put("home", true) }
            "recents" -> buildJsonObject { put("recents", true) }
            else -> return null
        }
        return listOf(step)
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
