package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStepsTool
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * «Найди красивые фото», «открой галерею найди самое красивое фото» — просьба о своих снимках. Модель
 * на телефоне на неё отказывала, а облачная отвечала «Не понял, что сделать на экране» (26.12).
 *
 * Самих снимков OMNIX не видит, поэтому «самое красивое» человек выбирает сам, а OMNIX открывает
 * галерею. Если назвали, что на снимке («фото моря»), это ищет поиск самой галереи.
 */
internal object PhotoRequest {

    private const val PHOTO = "(?:фото(?:граф\\p{L}*|чк\\p{L}*|к)?|фотк\\p{L}*|снимк\\p{L}*|снимок|селфи|photos?|pictures?|surat\\p{L}*)"
    private const val FIND = "(?:найди|найти|поищи|покажи|выбери|подбери|find|show|pick)"
    private const val GALLERY = "(?:галере\\p{L}*|gallery|galere[ýy]\\p{L}*)"

    /** Слова, которые ничего не говорят о том, что на снимке. */
    private const val PRAISE = "(?:мне|мо[ёеияйю]\\p{L}*|сво\\p{L}+|сам(?:ое|ую|ые|ый|ая|ых)|красив\\p{L}*|лучш\\p{L}*|хорош\\p{L}*|удачн\\p{L}*|последн\\p{L}*|" +
        "нов(?:ое|ую|ые|ый|ых)|стар(?:ое|ую|ые|ый|ых)|недавн\\p{L}*|все|одн[оу]|там|my|me|the|most|beautiful|best|latest|last|nice)"

    private const val IN_GALLERY = "(?:в|из|на|in|from)\\s+(?:мо\\p{L}+\\s+|the\\s+|my\\s+)?(?:$GALLERY|телефоне)"

    /** «Открой галерею и там» — начало, после которого идёт сама просьба. */
    private val OPENS_GALLERY =
        Regex("^(?:открой|открыть|запусти|зайди\\s+в|open)\\s+(?:мою\\s+|the\\s+|my\\s+)?$GALLERY\\s*,?\\s+(?:(?:и|а|потом|затем|там|and|then)\\s+)*(?=$FIND\\s)")
    private val ANY_PHOTO = Regex("^$FIND\\s+(?:$IN_GALLERY\\s+)?(?:$PRAISE\\s+)*$PHOTO(?:\\s+$IN_GALLERY)?$")
    private val SOME_PHOTO = Regex("^$FIND\\s+(?:$IN_GALLERY\\s+)?(?:$PRAISE\\s+)*(?:$PHOTO\\s+)?(?:с\\s+|со\\s+|of\\s+)?(.+?)(?:\\s+$IN_GALLERY)?$")

    /** [q] — строчными буквами и без знаков в конце; null — просят не о своих снимках. */
    fun parse(q: String): ToolCall? {
        val opened = OPENS_GALLERY.find(q)
        val asked = if (opened == null) q else q.substring(opened.range.last + 1)
        if (ANY_PHOTO.matches(asked)) return openGallery()
        // «Найди фото моря» без слова о галерее — это поиск в интернете, его решает ИИ.
        if (opened == null && !IN_GALLERY_WORDS.containsMatchIn(asked)) return null
        val subject = SOME_PHOTO.find(asked)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return searchGallery(subject)
    }

    private val IN_GALLERY_WORDS = Regex("(?:в|из|in|from)\\s+(?:мо\\p{L}+\\s+|the\\s+|my\\s+)?$GALLERY")

    private fun openGallery() = ToolCall(
        toolId = "device.open_app",
        arguments = buildJsonObject {
            put("app_name", "gallery")
            put("search", "фото")
        }
    )

    private fun searchGallery(subject: String) = ToolCall(
        toolId = ScreenStepsTool.TOOL_ID,
        arguments = buildJsonObject {
            putJsonArray("steps") {
                add(
                    buildJsonObject {
                        put("open", "gallery")
                        put("search", subject)
                    }
                )
            }
        }
    )
}
