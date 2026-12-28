package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.apps.AppSearch
import com.omnix.assistant.agent.automation.ScenarioVoiceCommand
import com.omnix.assistant.agent.media.MediaIntent
import com.omnix.assistant.agent.media.MediaIntentParser
import com.omnix.assistant.agent.media.MusicRequestParser
import com.omnix.assistant.agent.media.MusicStyle
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.memory.v2.MemoryExtractionEngine
import com.omnix.assistant.agent.pc.PcCommand
import com.omnix.assistant.agent.reminder.ReminderTimeParser
import com.omnix.assistant.agent.reminder.ReminderVoiceCommand
import com.omnix.assistant.agent.tools.productivity.ReminderTool
import com.omnix.assistant.agent.weather.WeatherQuestion
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

sealed interface FastRouteResult {
    data class HandledLocally(
        val toolCall: ToolCall? = null,
        val immediateVoiceResponse: String
    ) : FastRouteResult

    data object ForwardToLlm : FastRouteResult
}

/**
 * Fast Command Router v0.5 (Локальный NLU-движок с поддержкой Memory & Automation Governance)
 * Время срабатывания: < 10 миллисекунд.
 */
@Singleton
class FastCommandRouter @Inject constructor() {

    /**
     * Распознавание речи иногда режет глагол команды на две части: «по звони маме»,
     * «на бери», «от крой ютуб». Склеиваем только в начале фразы и только известные
     * глаголы, иначе «по звонку» или «на берегу» превратились бы в команды.
     */
    private fun joinSplitCommandVerb(text: String): String =
        SPLIT_VERBS.fold(text) { acc, (parts, whole) -> acc.replace(parts, whole) }

    /** Какое приложение открывает [part] и больше ничего не делает. */
    private fun openedApp(part: String): String? {
        val call = (route(part) as? FastRouteResult.HandledLocally)?.toolCall ?: return null
        if (call.toolId != "device.open_app" || "search" in call.arguments) return null
        return (call.arguments["app_name"] as? JsonPrimitive)?.contentOrNull
    }

    fun route(rawQuery: String): FastRouteResult {
        val q = CommandText.normalize(rawQuery).lowercase()
            .replace(Regex("^(джей|диджей)[,\\s]*"), "")
            .trim()
            .let { joinSplitCommandVerb(it) }
            .let { CommandText.withoutThisPhone(it) }

        if (q.isEmpty()) return FastRouteResult.ForwardToLlm
        // Длинный текст или несколько строк — не команда, а сообщение (владелец 13.12 вставил
        // заметку о себе — «плей» внутри «дисплей» включило плеер). Такое решает ИИ.
        if (rawQuery.contains('\n') || q.split(Regex("\\s+")).size > MAX_COMMAND_WORDS) return FastRouteResult.ForwardToLlm
        // «Не надо фонарик включать» включало фонарик (24.12): просьба НЕ делать — не команда.
        if (NEGATED_COMMAND.containsMatchIn(q)) return FastRouteResult.ForwardToLlm

        // 0. Смена модели ИИ голосом («переключись на Pro», «ответь умнее»).
        //    Раньше остальных правил: «модель» ниже — это вопрос о телефоне.
        AiModelVoiceCommand.parse(q)?.let { command ->
            val (argument, reply) = when (command) {
                is AiModelVoiceCommand.Command.Switch -> command.choice.storageKey to "Переключаю модель."
                AiModelVoiceCommand.Command.Ask -> AiModelVoiceCommand.ARG_CURRENT to "Смотрю."
            }
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(
                    toolId = AiModelVoiceCommand.TOOL_ID,
                    arguments = buildJsonObject { put("choice", argument) }
                ),
                immediateVoiceResponse = reply
            )
        }

        // 0.03 «Кто звонил», «добавь последнего звонившего в контакты», «что у меня завтра»: ответ уже в телефоне.
        PhoneLookCommand.parse(q)?.let { return FastRouteResult.HandledLocally(toolCall = it, immediateVoiceResponse = "Смотрю.") }

        // 0.04 «Найди красивые фото», «открой галерею найди самое красивое фото».
        PhotoRequest.parse(q)?.let { return FastRouteResult.HandledLocally(toolCall = it, immediateVoiceResponse = "Открываю галерею.") }

        // 0.05 «Открой настройки, листай вниз и вернись назад»: раньше оставалось одно «листай» (25.12).
        ScreenVoiceCommand.chain(q, ::openedApp)?.let { request ->
            return FastRouteResult.HandledLocally(toolCall = request.call, immediateVoiceResponse = request.reply)
        }

        // 0.1 «Открой ютуб и найди котиков», «найди на ютубе котиков».
        AppSearch.parse(q)?.let { search ->
            return FastRouteResult.HandledLocally(
                toolCall = search.pick?.let { ScreenVoiceCommand.openFindAndPick(search.app, search.query, it) } ?: ToolCall(
                    toolId = "device.open_app",
                    arguments = buildJsonObject {
                        put("app_name", search.app)
                        put("search", search.query)
                    }
                ),
                immediateVoiceResponse = "Ищу."
            )
        }

        // 0.8 Ответ на сработавшее напоминание: «готово», «отложи на 10 минут» — и «какие у меня напоминания».
        //     Только фраза целиком; есть ли что отмечать, решает инструмент
        //     («нет активного напоминания»). Раньше правила 0.9: «напомни позже».
        ReminderVoiceCommand.parse(q)?.let { command ->
            val action = when (command) {
                ReminderVoiceCommand.Command.Done -> ReminderVoiceCommand.ACTION_DONE
                is ReminderVoiceCommand.Command.Snooze -> ReminderVoiceCommand.ACTION_SNOOZE
                is ReminderVoiceCommand.Command.Cancel -> ReminderVoiceCommand.ACTION_CANCEL
                ReminderVoiceCommand.Command.ShowAll -> ReminderVoiceCommand.ACTION_LIST
            }
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(
                    toolId = ReminderVoiceCommand.TOOL_ID,
                    arguments = buildJsonObject {
                        put(ReminderVoiceCommand.ARG_ACTION, action)
                        if (command is ReminderVoiceCommand.Command.Snooze) {
                            put(ReminderVoiceCommand.ARG_MINUTES, command.minutes)
                        }
                        if (command is ReminderVoiceCommand.Command.Cancel) {
                            put(ReminderVoiceCommand.ARG_ABOUT, command.about)
                        }
                    }
                ),
                immediateVoiceResponse = "Секунду."
            )
        }

        // 0.85 «Какие у меня сценарии», «выключи сценарий про музыку», «удали утренний сценарий».
        ScenarioVoiceCommand.parse(q)?.let { command ->
            return FastRouteResult.HandledLocally(toolCall = scenarioCall(command), immediateVoiceResponse = "Секунду.")
        }
        // «Создай сценарий: когда подключу наушники, включи музыку» — то же, что без вступления.
        // Остальное о сценарии решает ИИ: «создай сценарий: приду домой — включи музыку» не должно
        // включить музыку сейчас.
        NEW_SCENARIO.find(q)?.let { intro ->
            val rule = route(q.substring(intro.range.last + 1))
            val creates = (rule as? FastRouteResult.HandledLocally)?.toolCall?.toolId == CREATE_SCENARIO
            return if (creates) rule else FastRouteResult.ForwardToLlm
        }

        // 0.9 Напоминание: «напомни в 18:00 позвонить маме», «через 20 минут…»,
        // «завтра в 10…». Раньше такая фраза уходила в облако, и сервер мог
        // просто ответить «хорошо» без всякого действия. Время и текст разбирает
        // сам инструмент. Без времени в фразе правило не срабатывает.
        if (ReminderTimeParser.isReminderRequest(q) &&
            ReminderTimeParser.parse(q, System.currentTimeMillis()) !is ReminderTimeParser.Result.NoTime
        ) {
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(
                    toolId = ReminderTool.TOOL_ID,
                    arguments = buildJsonObject { put("phrase", q) }
                ),
                immediateVoiceResponse = "Ставлю напоминание."
            )
        }

        // 0.95 Будильник и таймер: «разбуди в 6:30», «таймер на 30 секунд».
        //      Раньше такая фраза уходила в облако и без интернета не работала.
        AlarmVoiceCommand.parse(q)?.let { command ->
            val (arguments, reply) = when (command) {
                is AlarmVoiceCommand.Command.Alarm -> buildJsonObject {
                    put("type", "alarm")
                    put("value", command.hour)
                    put("minute", command.minute)
                } to "Ставлю будильник."
                is AlarmVoiceCommand.Command.Timer -> buildJsonObject {
                    put("type", "timer")
                    put("value", ((command.seconds + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE).coerceAtLeast(1))
                    put("seconds", command.seconds)
                } to "Ставлю таймер."
                is AlarmVoiceCommand.Command.CancelAlarm -> buildJsonObject {
                    put("type", "alarm")
                    put("action", "cancel")
                    command.hour?.let { put("value", it) }
                    if (command.hour != null) put("minute", command.minute)
                } to "Выключаю будильник."
                AlarmVoiceCommand.Command.CancelTimer -> buildJsonObject {
                    put("type", "timer")
                    put("action", "cancel")
                } to "Открываю таймеры."
            }
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(toolId = AlarmVoiceCommand.TOOL_ID, arguments = arguments),
                immediateVoiceResponse = reply
            )
        }

        // 0.98 «… на компьютере»: понятые команды уже ушли на компьютер (PcCommand), остальное
        //      решает ИИ — на телефоне такую фразу выполнять нельзя.
        if (PcCommand.isAboutPc(q)) return FastRouteResult.ForwardToLlm

        // 0.985 «Забудь …»: память не удаляется ни сама, ни по просьбе (владелец, 23.12).
        //       Раньше вопросов: «забудь, где я живу» — приказ, а не вопрос «где».
        MemoryExtractionEngine.forgetTarget(q)?.let { said ->
            val target = said.replace(FORGET_LEADING, "").trim(',', '.', '!', ' ', '-', '—')
            // «забудь об этом», «забудь, неважно» — реплика в разговоре, а не что стереть.
            // «забудь всё, что я говорил про отпуск, мы не едем» — тоже.
            if (target.isNotEmpty() && target !in FORGET_NOT_A_TARGET && !target.startsWith("это") && !target.contains(',')) {
                return FastRouteResult.HandledLocally(immediateVoiceResponse = MEMORY_IS_NOT_DELETED)
            }
        }

        // «Удали всё, что ты обо мне помнишь»: ИИ отвечал «удалил», хотя память цела (23.12).
        if (ERASE_MEMORY.containsMatchIn(q) && !DEVICE_MEMORY.containsMatchIn(q)) {
            return FastRouteResult.HandledLocally(immediateVoiceResponse = MEMORY_IS_NOT_DELETED)
        }

        // 0.99 Вопрос «как/почему/что такое…» или просьба написать текст — не команда
        //      телефону: «как сделать скриншот», «что такое bluetooth», «почему темнеет»
        //      раньше выполняли действие вместо ответа. Такое решает ИИ.
        if (KNOWLEDGE_REQUEST.containsMatchIn(q)) return FastRouteResult.ForwardToLlm
        // Разговор о предмете, а не просьба: «скриншот это что», «блютуз наушники какие
        // купить», «громкость у телевизора как настроить», «яркость солнца вредна».
        if (ABOUT_A_THING.containsMatchIn(q) && !WEATHER_ASK.containsMatchIn(q)) return FastRouteResult.ForwardToLlm

        // 1.1 Новый сценарий ("Когда подключатся наушники — включи музыку")
        //     Только с глаголом-приказом и без признаков вопроса: «Когда зарядится
        //     телефон?» раньше молча создавало правило «при низком заряде — музыка».
        if ((q.startsWith("когда") || q.startsWith("при подключении") || q.startsWith("если")) &&
            AUTOMATION_ACTION_VERB.containsMatchIn(q) && !AUTOMATION_QUESTION.containsMatchIn(q)
        ) {
            val isHeadphones = q.contains("наушник") || q.contains("гарнитур")
            // Пропажа сети и постановка на зарядку — других событий нет: такие фразы уходят ИИ,
            // который честно скажет, что не замечает их (раньше создавалось обратное событие).
            val wifiLost = WIFI_LOST.containsMatchIn(q)
            // «вайфа» — чтобы ловить и «к вайфаю», «вайфаем».
            val isWifi = !wifiLost && (q.contains("вайфа") || q.contains("wifi") || q.contains("интернет"))
            val isBattery = LOW_BATTERY.containsMatchIn(q)

            // Действие должно быть названо явно: без него правило не создаём
            // (раньше по умолчанию подставлялось «включить музыку»).
            val actionTool = when {
                q.contains("музык") || q.contains("трек") || q.contains("песн") || q.contains("плей") -> "media.control"
                q.contains("фонарик") -> "device.flashlight"
                q.contains("тише") || q.contains("громче") || q.contains("звук") ||
                    q.contains("громкост") || q.contains("убав") || q.contains("прибав") -> "device.volume"
                q.contains("телеграм") || q.contains("тг") -> "device.open_app"
                automationPhrase(rawQuery) != null -> "voice.say"
                else -> null
            }

            if ((isHeadphones || isWifi || isBattery) && actionTool != null) {
                val triggerType = when {
                    isHeadphones && (q.contains("отключ") || q.contains("сниму")) -> "HEADPHONES_DISCONNECTED"
                    isHeadphones -> "HEADPHONES_CONNECTED"
                    isBattery -> "BATTERY_LOW"
                    isWifi -> "WIFI_CONNECTED"
                    else -> "HEADPHONES_CONNECTED"
                }

                val actionParams = when (actionTool) {
                    "media.control" -> buildJsonObject { put("action", automationMediaIntent(q).action) }
                    "device.flashlight" -> buildJsonObject { put("enabled", !q.contains("выключ")) }
                    "device.volume" -> automationVolume(q)
                    "device.open_app" -> buildJsonObject { put("app_name", "telegram") }
                    "voice.say" -> buildJsonObject { put("text", automationPhrase(rawQuery).orEmpty()) }
                    else -> buildJsonObject { }
                }

                return FastRouteResult.HandledLocally(
                    toolCall = ToolCall(
                        toolId = CREATE_SCENARIO,
                        arguments = buildJsonObject {
                            // Имя сценария соберёт сам инструмент из события и действия.
                            put("trigger_type", triggerType)
                            put("tool_action", actionTool)
                            put("action_params", actionParams)
                            // Фразу «автоматизация сработала» не подставляем: OMNIX озвучит
                            // сам результат действия (громкость, погоду…).
                            if (actionTool == "voice.say") {
                                put("voice_announcement", automationPhrase(rawQuery).orEmpty())
                            }
                        }
                    ),
                    immediateVoiceResponse = "Создаю сценарий."
                )
            }
            // Это просьба о сценарии, но событие или действие быстрый разбор не понял:
            // пусть решает ИИ. Иначе «когда поставлю на зарядку — скажи…» уходило
            // в «проверить заряд» ниже. «Если не трудно, включи музыку» сюда не попадает.
            if (isHeadphones || isWifi || wifiLost || q.contains("заряд") || q.contains("батаре")) {
                return FastRouteResult.ForwardToLlm
            }
        }

        // 2. Приветствия и «ты тут?» не перехватываются шаблоном: отвечает ИИ,
        //    живо и на языке пользователя (раньше — «Приветствую. Я готов
        //    к работе.» на любое «привет», скриншот владельца 2026-10-21).

        // 2.1 Персональный аудио-брифинг в ухо ("Джарвис, брифинг", "Утренняя сводка", "Что нового")
        // Только просьба о сводке: «что нового в iOS» и «сводка погоды» — не брифинг.
        if (q.contains("брифинг") || q in BRIEFING_PHRASES) {
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(toolId = "productivity.ear_briefing", arguments = JsonObject(emptyMap())),
                immediateVoiceResponse = "Формирую персональный брифинг."
            )
        }

        // 2.2 Мгновенный голосовой перевод в ухо ("Джарвис, переведи на английский...", "Как переводится...")
        val howToSay = HOW_TO_SAY.find(q)
        if (q.startsWith("переведи") || q.startsWith("как переводится") || q == "переводчик" || q.contains("режим переводчика") || howToSay != null) {
            val targetLang = when {
                q.contains("на английск") || q.contains("по-английски") || q.contains("in english") -> "en"
                q.contains("на туркменск") || q.contains("по-туркменски") || q.contains("türkmen") -> "tk"
                q.contains("на турецк") || q.contains("по-турецки") || q.contains("türkçe") -> "tr"
                // Узбекский и казахский раньше молча переводились на русский.
                q.contains("на узбекск") || q.contains("по-узбекски") || q.contains("o'zbek") -> "uz"
                q.contains("на казахск") || q.contains("по-казахски") || q.contains("қазақ") -> "kk"
                q.contains("на немецк") || q.contains("по-немецки") || q.contains("auf deutsch") -> "de"
                q.contains("на китайск") || q.contains("по-китайски") -> "zh"
                q.contains("на арабск") || q.contains("по-арабски") -> "ar"
                else -> "ru"
            }

            val textToTranslate = howToSay?.groupValues?.get(1)?.trim()
                ?: q.replace(Regex("^(переведи на [а-яa-z]+|переведи фразу|переведи|как переводится|переводчик)\\s*"), "").trim()
            // «Переведи деньги маме», «переведи дух», «переводчик нужен в Турции?» — не перевод:
            // без названного языка переводим только «как переводится …» и чужой текст.
            val isTranslation = (targetLang != "ru" && (howToSay != null || !q.startsWith("как "))) || q.startsWith("как переводится") ||
                q.startsWith("переведи фразу") || textToTranslate.any { it.isLetter() && it !in CYRILLIC }
            if (textToTranslate.isNotEmpty() && isTranslation) {
                return FastRouteResult.HandledLocally(
                    toolCall = ToolCall(
                        toolId = "intelligence.translate",
                        arguments = buildJsonObject {
                            put("text", textToTranslate)
                            put("target_lang", targetLang)
                        }
                    ),
                    immediateVoiceResponse = "Перевожу."
                )
            }
        }

        // 2.9 Поиск песни: «найди песню X», «включи песню X», «play song X».
        // Раньше «включи песню X» уходило в media.control PLAY, а «найди песню X»
        // в web_search (скриншот владельца: «точных данных не найдено»).
        // Стиль вместо названия: «включи восточную музыку», «поставь что-нибудь спокойное», «включи джаз».
        // Раньше это искалось в Hiňlen дословно («восточную музыку») и OMNIX отвечал «Не нашёл».
        MusicStyle.fromPhrase(q)?.let { return musicStyleRoute(it) }

        MusicRequestParser.parseExplicit(q)?.let { return musicSearchRoute(it) }

        // 3. Управление медиа и музыкой (через нормализацию намерения)
        // Важно: "включи музыку" -> PLAY_MEDIA, а не NEXT_TRACK.
        MediaIntentParser.parse(q)?.let { mediaIntent ->
            // Громкость медиа («сделай музыку громче») — это device.volume,
            // а не media.control.
            if (mediaIntent == MediaIntent.VOLUME_UP || mediaIntent == MediaIntent.VOLUME_DOWN) {
                return FastRouteResult.HandledLocally(
                    toolCall = ToolCall(
                        toolId = "device.volume",
                        arguments = buildJsonObject {
                            put("action", if (mediaIntent == MediaIntent.VOLUME_UP) "up" else "down")
                        }
                    ),
                    immediateVoiceResponse = if (mediaIntent == MediaIntent.VOLUME_UP) {
                        "Делаю музыку громче."
                    } else {
                        "Делаю музыку тише."
                    }
                )
            }

            val voice = when (mediaIntent) {
                MediaIntent.PLAY_MEDIA -> "Включаю музыку."
                MediaIntent.PAUSE_MEDIA -> "Ставлю музыку на паузу."
                MediaIntent.RESUME_MEDIA -> "Продолжаю воспроизведение."
                MediaIntent.NEXT_TRACK -> "Включаю следующий трек."
                MediaIntent.PREVIOUS_TRACK -> "Переключаю назад."
                MediaIntent.STOP_MEDIA -> "Останавливаю воспроизведение."
                MediaIntent.TOGGLE_PLAY_PAUSE -> "Переключаю воспроизведение."
                MediaIntent.VOLUME_UP, MediaIntent.VOLUME_DOWN -> "Изменяю громкость."
            }
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(
                    toolId = "media.control",
                    arguments = buildJsonObject { put("action", mediaIntent.action) }
                ),
                immediateVoiceResponse = voice
            )
        }

        // 4. Фонарик
        // «свет» — только отдельным словом: «включи светлую тему» не про фонарик.
        if (FLASHLIGHT_WORD.containsMatchIn(q) || q.contains("вспышк") || q.contains("посвети") || LIGHT_WORD.containsMatchIn(q)) {
            val isOff = q.contains("выключ") || q.contains("погаси") || q.contains("туши") || q.contains("выруби")
            // «Фонарик» без глагола — только как вся фраза: «купил новый фонарик» не команда.
            val isToggle = q.contains("включ") || q.contains("зажги") || q.contains("посвети") || q == "фонарик" || q.contains("вруби") || q == "дай свет"
            if (isOff || isToggle) {
                val enabled = !isOff
                return FastRouteResult.HandledLocally(
                    toolCall = ToolCall(
                        toolId = "device.flashlight",
                        arguments = buildJsonObject { put("enabled", enabled) }
                    ),
                    immediateVoiceResponse = if (enabled) "Фонарик включён." else "Фонарик выключен."
                )
            }
        }

        // 5. Громкость
        // «Прибавь яркость» — это яркость (правило 5.1), а не громкость.
        val aboutBrightness = q.contains("яркост") || q.contains("ярче")
        // Целыми словами и только командой: «громкое дело», «тишина», «прибавка к зарплате»,
        // «какой звук у кота» раньше меняли громкость («Сделал громче»).
        if (!aboutBrightness && isVolumeCommand(q)) {
            // Вопрос — это не просьба: «какая громкость?» отвечает числом и ничего не меняет.
            if (VOLUME_ASK.containsMatchIn(q)) {
                return FastRouteResult.HandledLocally(
                    toolCall = ToolCall(
                        toolId = "device.volume",
                        arguments = buildJsonObject { put("action", "get") }
                    ),
                    immediateVoiceResponse = "Смотрю громкость."
                )
            }
            val percentMatch = Regex("""(\d+)\s*(%|процент)""").find(q)
                ?: VOLUME_NUMBER.find(q)?.takeUnless { VOLUME_STEP_WORD.containsMatchIn(q) }
            val namedPercent = VOLUME_NAMED.firstOrNull { (word, _) -> word.containsMatchIn(q) }?.second
            if (percentMatch != null || namedPercent != null) {
                val percent = percentMatch?.groupValues?.get(1)?.toIntOrNull() ?: namedPercent ?: 50
                return FastRouteResult.HandledLocally(
                    toolCall = ToolCall(
                        toolId = "device.volume",
                        arguments = buildJsonObject {
                            put("action", "set")
                            put("percent", percent)
                        }
                    ),
                    immediateVoiceResponse = "Устанавливаю громкость на $percent процентов."
                )
            }

            val action = when {
                q.contains("максимум") || q.contains("на всю") || q.contains("на полную") -> "max"
                q.contains("без звука") || q.contains("выключи звук") || q.contains("заглуши") || MUTE_WORD.containsMatchIn(q) -> "mute"
                VOLUME_DOWN_WORD.containsMatchIn(q) -> "down"
                VOLUME_UP_WORD.containsMatchIn(q) -> "up"
                // 24.12: «громкость ноль» прибавляла звук — всё непонятое считалось просьбой «громче».
                else -> return FastRouteResult.ForwardToLlm
            }

            val voice = when (action) {
                "max" -> "Громкость на максимуме."
                "mute" -> "Звук полностью отключен."
                "down" -> "Сделал тише."
                "up" -> "Сделал громче."
                else -> "Громкость изменена."
            }

            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(
                    toolId = "device.volume",
                    arguments = buildJsonObject { put("action", action) }
                ),
                immediateVoiceResponse = voice
            )
        }

        // 5.1 Яркость экрана
        // Алгоритм (в туле): canWrite() → YES: реально изменить яркость;
        // NO: открыть системный экран ACTION_MANAGE_WRITE_SETTINGS.
        // Здесь определяем намерение: «до N» — абсолютный percent,
        // «на N» — относительный delta, без числа — глаголы ±10 / чтение.
        // «почему темнеет в 5 вечера» ставило яркость 5 %: «ярче/темнее» — только командой.
        if (q.contains("яркост") || q.contains("brightness") || isScreenShadeCommand(q) || TOO_BRIGHT.containsMatchIn(q) || TOO_DARK.containsMatchIn(q)) {
            val percentMatch = Regex("""(\d+)\s*(%|процент)""").find(q)
            val numberMatch = Regex("""(\d+)""").find(q)
            val number = percentMatch?.groupValues?.get(1)?.toIntOrNull()
                ?: numberMatch?.groupValues?.get(1)?.toIntOrNull()

            val isDecrease = (q.contains("меньш") || q.contains("пониз") ||
                q.contains("убав") || q.contains("темне") || q.contains("тускл") || TOO_BRIGHT.containsMatchIn(q)) &&
                !TOO_DARK.containsMatchIn(q)

            val arguments = when {
                // «на максимум / на всю» → 100, «на минимум» → 0
                q.contains("максимум") || q.contains("на всю") || q.contains("по максимум") ->
                    buildJsonObject { put("percent", 100) }
                q.contains("минимум") || q.contains("по минимум") || q.contains("на минимальн") ->
                    buildJsonObject { put("percent", 0) }

                // «увеличь/уменьши яркость НА N» → относительное смещение
                number != null && q.contains(" на ") ->
                    buildJsonObject { put("delta", if (isDecrease) -number else number) }

                // «яркость до N» / «яркость N процентов» → абсолютное значение
                number != null ->
                    buildJsonObject { put("percent", number) }

                // Глаголы без числа: ярче/темнее ±10
                isDecrease -> buildJsonObject { put("delta", -10) }
                q.contains("ярче") || q.contains("увелич") || q.contains("прибав") || TOO_DARK.containsMatchIn(q) ->
                    buildJsonObject { put("delta", 10) }

                // Просто «какая яркость» — чтение текущего значения.
                else -> buildJsonObject { }
            }

            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(toolId = "device.brightness", arguments = arguments),
                immediateVoiceResponse = "Настраиваю яркость."
            )
        }

        // 5.2 Погода
        // Честный флоу v0.2 (никакого зашитого города):
        //   «Какая погода?»          → LocationProvider (GPS) → WeatherProvider
        //   «Погода в Берлине?»      → Geocoder → WeatherProvider
        // Город после «в/во» передаётся параметром location; без города —
        // пустые аргументы, тул сам определит местоположение.
        if ((((q.contains("погод") && !q.contains("погоди")) || q.contains("weather")) && !WEATHER_NOT_A_PLACE.containsMatchIn(q)) ||
            WEATHER_ASK.containsMatchIn(q)
        ) {
            val asked = WeatherQuestion.parse(q)
            val city = asked.place?.let(::normalizeCityName)?.takeIf { !isCurrentLocationKeyword(it) }
            val arguments = buildJsonObject {
                city?.let { put("location", it) }
                if (asked.daysAhead > 0) put("days_ahead", asked.daysAhead)
            }

            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(toolId = "intelligence.weather", arguments = arguments),
                immediateVoiceResponse = "Запрашиваю погоду."
            )
        }

        // 6. Батарея. Команда энергосбережения — многошаговый сценарий,
        // а не запрос текущего процента; её должен увидеть планировщик.
        if ((q.contains("эконом") || q.contains("сохрани заряд")) &&
            (q.contains("батаре") || q.contains("заряд"))
        ) {
            return FastRouteResult.ForwardToLlm
        }
        // Только про заряд телефона: «зарядка утром», «батарея отопления»,
        // «аккумулятор для машины» — не системный заряд.
        if (isBatteryQuestion(q)) {
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(toolId = "system.battery", arguments = JsonObject(emptyMap())),
                immediateVoiceResponse = "Проверяю заряд батареи."
            )
        }

        // 7. Время и дата
        // Только вопрос о текущем времени/дате: «назови случайное число», «дата рождения
        // Пушкина», «сколько времени ехать до Мары» раньше отвечали часами.
        if (isCurrentTimeQuestion(q)) {
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(toolId = "system.time", arguments = JsonObject(emptyMap())),
                immediateVoiceResponse = "Проверяю время."
            )
        }

        // 8. Скриншот
        if (SCREENSHOT_WORD.containsMatchIn(q)) {
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(toolId = "device.screenshot", arguments = JsonObject(emptyMap())),
                immediateVoiceResponse = "Делаю скриншот экрана."
            )
        }

        // 8.1 Считывание контента экрана ("Джарвис, что на экране?", "Прочитай экран")
        if (q.contains("что на экране") || q.contains("прочитай экран") || SCREEN_TEXT_QUESTION.containsMatchIn(q) || q == "экран") {
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(toolId = "accessibility.screen_reader", arguments = JsonObject(emptyMap())),
                immediateVoiceResponse = "Считываю информацию с экрана."
            )
        }

        // 8.2 Действия на экране («нажми на войти», «листай вниз», «вернись назад»)
        ScreenVoiceCommand.parse(q)?.let { request ->
            return FastRouteResult.HandledLocally(toolCall = request.call, immediateVoiceResponse = request.reply)
        }

        // 9. Режим «Не беспокоить» (DND)
        // Только как режим: «не беспокоить меня этим» — просьба в разговоре.
        if ((q.contains("не беспокоить") && (q.contains("режим") || DND_VERB.containsMatchIn(q) || q == "не беспокоить")) ||
            q.contains("режим тишины") || q.contains("без уведомлений")
        ) {
            val isOff = q.contains("выключ") || q.contains("отключ")
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(toolId = "device.dnd", arguments = buildJsonObject { put("enabled", !isOff) }),
                immediateVoiceResponse = if (!isOff) "Режим 'Не беспокоить' активирован." else "Режим 'Не беспокоить' отключен."
            )
        }

        // 10. Навигация и карты
        val navigation = NAVIGATION_START.find(q)
        if (navigation != null) {
            val dest = stripPoliteFillers(q.substring(navigation.range.last + 1).trim())
            if (dest.isNotEmpty()) {
                return FastRouteResult.HandledLocally(
                    toolCall = ToolCall(toolId = "location.navigation", arguments = buildJsonObject { put("destination", dest) }),
                    immediateVoiceResponse = "Прокладываю маршрут в $dest."
                )
            }
        }

        // 11. Телефонный звонок
        // «срочно позвони Мердану», «пожалуйста, позвони маме» — то же, что «позвони …».
        val callQ = q.replace(CALL_LEADING_FILLER, "")
        if (CALL_VERB.containsMatchIn(callQ)) {
            // «позвони маме, пожалуйста», «позвони, пожалуйста, маме», «позвони-ка маме»:
            // вежливость не часть имени контакта, иначе поиск никого не находит.
            val contact = stripPoliteFillers(
                callQ.replace(Regex("^(позвони|набери|вызови)(?:-ка)?[\\s,]*(?:на номер\\s+|по номеру\\s+|на\\s+(?=[+\\d]))?"), "")
            )
            val isNumber = contact.isNotEmpty() && contact.all { it.isDigit() || it in "+-() " }
            // «набери воды», «вызови такси до аэропорта» — не звонок контакту.
            if (isNumber || (contact.isNotEmpty() && !NOT_A_CONTACT.containsMatchIn(contact) && contact.split(' ').size <= MAX_CONTACT_WORDS)) {
                return FastRouteResult.HandledLocally(
                    toolCall = ToolCall(toolId = "communication.call", arguments = buildJsonObject { put("recipient", contact) }),
                    immediateVoiceResponse = "Набираю $contact."
                )
            }
        }

        // 12. Запуск приложений
        // Фразы про Bluetooth/Wi-Fi сюда не попадают: «открой настройки
        // блютуз» должно открыть системный экран Bluetooth (секция 13),
        // а не приложение «Настройки».
        if (!BLUETOOTH_WORD.containsMatchIn(q) &&
            !q.contains("вайфай") && !q.contains("wifi") && !q.contains("wi-fi") &&
            (q.startsWith("открой") || q.startsWith("запусти") || q.startsWith("включи") ||
                q.startsWith("перейди в") || q.startsWith("вруби") ||
                VoiceAppCommand.hasLaunchVerb(q))
        ) {
            val app = when {
                q.contains("телеграм") || q.contains("telegram") || q.contains("телегу") || TG_WORD.containsMatchIn(q) -> "telegram"
                VoiceAppCommand.mentionsYoutube(q) -> "youtube"
                q.contains("ватсап") || q.contains("whatsapp") || q.contains("вацап") -> "whatsapp"
                q.contains("камер") || q.contains("camera") || q.contains("фотк") -> "camera"
                q.contains("хром") || q.contains("chrome") || q.contains("браузер") -> "chrome"
                q.contains("спотифай") || q.contains("spotify") || q.contains("плеер") -> "spotify"
                q.contains("настройк") -> "settings"
                q.contains("калькулятор") -> "calculator"
                MAPS_WORD.containsMatchIn(q) || q.contains("maps") || q.contains("навигатор") -> "maps"
                else -> EXTRA_APPS.entries.firstOrNull { (_, word) -> word.containsMatchIn(q) }?.key.orEmpty()
            }

            if (app.isNotEmpty()) {
                // «Открой YouTube и найди UFC» — это НЕ одиночный запуск приложения:
                // уходим в планировщик, который построит UI-цепочку
                // (открыть → поле поиска → ввод → VERIFY результата).
                if (q.contains("найди") || q.contains("поищи") || q.contains("ищи") || q.contains("найти")) {
                    return FastRouteResult.ForwardToLlm
                }

                val appTitle = when (app) {
                    "telegram" -> "Telegram"
                    "youtube" -> "YouTube"
                    "whatsapp" -> "WhatsApp"
                    "camera" -> "Камеру"
                    "chrome" -> "Chrome"
                    "spotify" -> "Музыку"
                    "settings" -> "Настройки"
                    "calculator" -> "Калькулятор"
                    "maps" -> "Карты"
                    else -> app
                }

                return FastRouteResult.HandledLocally(
                    toolCall = ToolCall(
                        toolId = "device.open_app",
                        arguments = buildJsonObject { put("app_name", app) }
                    ),
                    immediateVoiceResponse = "Открываю $appTitle."
                )
            }
        }

        // 13. Bluetooth & Wi-Fi
        // Честный UX: OMNIX не переключает Bluetooth/Wi-Fi сам (Android 10+
        // и 13+ запрещают приложениям это делать), а сообщает текущее состояние
        // и открывает системный экран, где переключение выполняет пользователь.
        // Роутер передаёт тулу намерение (enable/disable/toggle/status) —
        // итоговую фразу формирует тул по реальному результату.
        if (BLUETOOTH_WORD.containsMatchIn(q)) {
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(
                    toolId = "device.bluetooth",
                    arguments = buildJsonObject { put("action", resolveToggleIntent(q)) }
                ),
                immediateVoiceResponse = "Проверяю Bluetooth."
            )
        }
        val explicitWifiQuery = q.contains("вайфай") || q.contains("wifi") || q.contains("wi-fi") ||
            (q.contains("интернет") && isInternetConnectivityCommand(q))
        if (explicitWifiQuery) {
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(
                    toolId = "device.wifi",
                    arguments = buildJsonObject { put("action", resolveToggleIntent(q)) }
                ),
                immediateVoiceResponse = "Проверяю Wi-Fi."
            )
        }

        // 14. Информация об устройстве
        // «Модель» и «характеристики» — только про свой телефон: «языковая модель»,
        // «характеристики iPhone 17» раньше отвечали данными этого телефона.
        if (isOwnDeviceQuestion(q)) {
            return FastRouteResult.HandledLocally(
                toolCall = ToolCall(toolId = "system.device_info", arguments = JsonObject(emptyMap())),
                immediateVoiceResponse = "Получаю информацию об устройстве."
            )
        }

        // 15. «Включи X» / «поставь X» без слова «песня»: всё остальное уже проверено
        // выше, значит это название песни или исполнитель.
        MusicRequestParser.parseBare(q)?.let { return musicSearchRoute(it) }

        return FastRouteResult.ForwardToLlm
    }

    private fun isVolumeCommand(q: String): Boolean {
        // «сделай громче голос в видео», «звук моего голоса красивее» — про запись, не про телефон.
        if (VOLUME_NOT_DEVICE.containsMatchIn(q)) return false
        if (q.contains("звук") && q.any { it.isDigit() }) return true
        if (MUTE_WORD.containsMatchIn(q) || q.contains("без звука")) return true
        // «тише едешь — дальше будешь»: одно слово громкости — команда только в короткой фразе.
        if (VOLUME_WORD.containsMatchIn(q) && (q.contains("громкост") || q.split(' ').size <= SHORT_VOLUME_WORDS || SOUND_VERB.containsMatchIn(q))) {
            return true
        }
        if (q.contains("звук") && (q.contains("на полную") || q.contains("на максимум") || q.contains("до максимума"))) return true
        if (q.startsWith("прибавь") || q.startsWith("убавь")) return true
        return q.contains("звук") && SOUND_VERB.containsMatchIn(q)
    }

    private fun isScreenShadeCommand(q: String): Boolean {
        if (!SHADE_WORD.containsMatchIn(q)) return false
        if (q.contains("фото") || q.contains("картин") || q.contains("изображен") || q.contains("цвет")) return false
        return q.startsWith("сделай") || q.contains("экран") || q.split(' ').size <= 2
    }

    private fun isBatteryQuestion(q: String): Boolean {
        if (PERCENT_LEFT.matches(q)) return true
        if (!(q.contains("батаре") || q.contains("заряд") || q.contains("аккумулятор"))) return false
        if (BATTERY_NOT_PHONE.any(q::contains)) return false
        return BATTERY_ASK.any(q::contains) || q in BATTERY_BARE
    }

    private fun isOwnDeviceQuestion(q: String): Boolean {
        if (q.contains("что за телефон") || q.contains("версия андроид")) return true
        if (!(q.contains("модел") || q.contains("характеристик"))) return false
        return OWN_DEVICE.any(q::contains)
    }

    /**
     * Какое действие с музыкой выполнить в правиле автоматизации: «…поставь
     * музыку на паузу» — пауза, а не воспроизведение (раньше всегда PLAY).
     * Громкость здесь не выбирается: её правило задаёт через device.volume.
     */
    /** Громкость в сценарии: «выключи звук» — mute, «убавь/тише» — down, «звук 30» — set 30%. */
    private fun automationVolume(q: String) = buildJsonObject {
        val percent = AUTOMATION_PERCENT.find(q)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
        when {
            q.contains("выключи звук") || q.contains("без звука") || q.contains("отключи звук") -> put("action", "mute")
            percent != null -> {
                put("action", "set")
                put("percent", percent)
            }
            q.contains("тише") || q.contains("убав") || q.contains("меньше") -> put("action", "down")
            else -> put("action", "up")
        }
    }

    private fun automationMediaIntent(q: String): MediaIntent {
        val parsed = MediaIntentParser.parse(q)
        if (parsed != null && parsed != MediaIntent.VOLUME_UP && parsed != MediaIntent.VOLUME_DOWN) return parsed
        val stop = q.contains("пауз") || q.contains("стоп") || q.contains("выключ") || q.contains("останов")
        return if (stop) MediaIntent.PAUSE_MEDIA else MediaIntent.PLAY_MEDIA
    }

    private fun musicStyleRoute(style: MusicStyle): FastRouteResult.HandledLocally =
        FastRouteResult.HandledLocally(
            toolCall = ToolCall(
                toolId = "media.play_search",
                arguments = buildJsonObject {
                    put("query", style.spokenRu)
                    put("style", style.name)
                }
            ),
            immediateVoiceResponse = "Включаю ${style.spokenRu}."
        )

    private fun musicSearchRoute(query: String): FastRouteResult.HandledLocally =
        FastRouteResult.HandledLocally(
            toolCall = ToolCall(
                toolId = "media.play_search",
                arguments = buildJsonObject { put("query", query) }
            ),
            immediateVoiceResponse = "Ищу «$query»."
        )

    /**
     * Слово «интернет» само по себе означает предмет web-поиска, а не Wi-Fi.
     * Локальный device route допустим только при явной команде управления или
     * вопросе о состоянии подключения.
     */
    private fun isInternetConnectivityCommand(query: String): Boolean {
        val controlVerb = listOf(
            "включ", "выключ", "отключ", "подключ", "переключ", "настрой",
            "работает", "не работает", "есть ли", "статус", "состояние"
        ).any(query::contains)
        return controlVerb || query in setOf("интернет", "проверь интернет")
    }

    /**
     * Определяет намерение пользователя по глаголам: включить / выключить /
     * переключить. Без глагола — запрос статуса.
     *
     * Проверка «выключить» идёт раньше «включить»: обе группы слов содержат
     * корень «ключ», но «вы…»-формы не должны попадать в enable.
     */
    private fun resolveToggleIntent(query: String): String = when {
        query.contains("выключи") || query.contains("выключить") ||
            query.contains("отключи") || query.contains("отключить") ||
            query.contains("выруби") || query.contains("выключай") -> "disable"
        query.contains("включи") || query.contains("включить") ||
            query.contains("вруби") || query.contains("включай") -> "enable"
        query.contains("переключи") || query.contains("переключить") -> "toggle"
        else -> "status"
    }

    /** Слова «здесь/тут/рядом» — не город, а указание на текущее местоположение. */
    private fun isCurrentLocationKeyword(value: String): Boolean {
        val v = value.lowercase()
        return v in setOf(
            "current_location", "current", "здесь", "тут", "рядом",
            "текущее местоположение", "мое местоположение", "моё местоположение"
        )
    }

    /**
     * Лёгкая нормализация названия города из падежной формы в именительную:
     * «в Берлине» → «Берлин», «в Ашхабаде» → «Ашхабад».
     *
     * Безопасные ограничения: убираем конечное «е» только если перед ним
     * согласная (не «в»/«й» и не гласная): «Москве» и «Дубае» не трогаем —
     * геокодер разберётся по неточному совпадению.
     */
    private fun normalizeCityName(raw: String): String {
        var city = raw.replaceFirstChar { it.uppercase() }
        if (city.length > 4 && city.endsWith("е")) {
            val prev = city[city.length - 2].lowercaseChar()
            if (prev.isLetter() && prev !in "вйаеёиоуыэюя") {
                city = city.dropLast(1)
            }
        }
        return city
    }
}

private const val SECONDS_PER_MINUTE = 60

/** «свет» отдельным словом («включи свет»), но не «светлая», «светофор», «рассвет». */
private val LIGHT_WORD = Regex("(?<!\\p{L})свет(?!\\p{L})")

private val TIME_NOW = Regex(
    "(?<!\\p{L})(?:который\\s+(?:сейчас\\s+)?час|сколько\\s+(?:сейчас\\s+)?времени|(?:какое|точное)\\s+(?:сейчас\\s+)?время(?!\\s+(?:года|суток))|" +
        "время\\s+сейчас|(?:какое|какой)\\s+(?:сегодня\\s+)?(?:число|день\\s+недели)|какой\\s+сегодня\\s+день$|какая\\s+(?:сегодня\\s+)?дата|" +
        "сегодняшн\\p{L}*\\s+(?:число|дата)|(?:число|дата)\\s+сегодня|what\\s+time\\s+is\\s+it|what(?:'s|\\s+is)\\s+the\\s+(?:time|date))(?!\\p{L})"
)

/** Продолжение, после которого это уже не вопрос о «сейчас»: «сколько времени ехать до …». */
private val TIME_NOT_NOW = Regex(
    "(?<!\\p{L})(?:займ\\p{L}*|нужно|надо|понадоб\\p{L}*|ехать|идти|лететь|осталось|до|был|была|было|будет)(?!\\p{L})"
)

/** Вопрос о текущем времени, дате или дне недели (правило 7). */
internal fun isCurrentTimeQuestion(q: String): Boolean {
    val t = q.trim().trimEnd('?', '.', '!')
    if (t in BARE_TIME_QUESTIONS) return true
    val match = TIME_NOW.find(t) ?: return false
    // После самого вопроса: «… займёт дорога», «… было в 1990» — не про сейчас.
    val tail = t.substring(match.range.last + 1)
    return !TIME_NOT_NOW.containsMatchIn(tail) && !tail.any { it.isDigit() }
}

/** «пожалуйста», «срочно», «сейчас» в начале или конце имени/адреса. */
private val TRAILING_POLITE_FILLERS = Regex(
    "(?:(?:^|[,\\s]+)(?:пожалуйста|срочно|сейчас|быстро|скорее|please|now))+[,.!\\s]*$"
)
private val LEADING_POLITE_FILLERS = Regex("^(?:(?:пожалуйста|срочно|please)(?:[,\\s]+|$))+")

private fun stripPoliteFillers(text: String): String =
    LEADING_POLITE_FILLERS.replace(TRAILING_POLITE_FILLERS.replace(text.trim().trimStart(',', ' '), ""), "").trim(' ', ',', '.', '!')

private const val CREATE_SCENARIO = "productivity.create_automation"

/** «Создай сценарий: …», «новый протокол …». */
private val NEW_SCENARIO = Regex(
    "^(?:(?:создай|сделай|добавь|запиши|придумай)(?:те)?\\s+)?(?:мне\\s+)?(?:новый\\s+|новую\\s+)?(?:сценарий|протокол|автоматизацию)\\s*[:,—-]?\\s+(?=когда|при|если)"
)

private fun scenarioCall(command: ScenarioVoiceCommand.Command): ToolCall = when (command) {
    ScenarioVoiceCommand.Command.ShowAll -> scenarioCall(ScenarioVoiceCommand.ACTION_LIST)
    is ScenarioVoiceCommand.Command.TurnOn -> scenarioCall(ScenarioVoiceCommand.ACTION_ON, command.about)
    is ScenarioVoiceCommand.Command.TurnOff -> scenarioCall(ScenarioVoiceCommand.ACTION_OFF, command.about, command.all)
    is ScenarioVoiceCommand.Command.Delete -> ToolCall(
        toolId = ScenarioVoiceCommand.DELETE_TOOL_ID,
        arguments = buildJsonObject { put(ScenarioVoiceCommand.ARG_TARGET, "сценарий ${command.about}".trim()) }
    )
}

private fun scenarioCall(action: String, about: String = "", all: Boolean = false) = ToolCall(
    toolId = ScenarioVoiceCommand.TOOL_ID,
    arguments = buildJsonObject {
        put(ScenarioVoiceCommand.ARG_ACTION, action)
        if (about.isNotEmpty()) put(ScenarioVoiceCommand.ARG_ABOUT, about)
        if (all) put(ScenarioVoiceCommand.ARG_ALL, true)
    }
)

/** Глагол-приказ в сценарии: «…включи музыку», «…поставь на паузу», «…скажи привет». */
private val AUTOMATION_ACTION_VERB = Regex(
    "(?<!\\p{L})(?:включи|включай|выключи|выключай|отключи|запусти|открой|поставь|ставь|сделай|" +
        "убавь|прибавь|вруби|выруби|останови|приостанови|зажги|погаси|скажи|говори|произнеси|поздоровайся)(?!\\p{L})"
)

/** «…скажи "сэр, салам"» → фраза после глагола, с регистром как в запросе. */
private val AUTOMATION_SAY = Regex(
    "(?<!\\p{L})(?:скажи|говори|произнеси)(?:\\s+мне)?[\\s:,—-]+(.+)$",
    RegexOption.IGNORE_CASE
)
private val AUTOMATION_GREET = Regex("(?<!\\p{L})поздоровайся(?!\\p{L})", RegexOption.IGNORE_CASE)

/** Фраза для правила «скажи …»; null — в запросе нет такого действия. */
internal fun automationPhrase(rawQuery: String): String? {
    val text = CommandText.normalize(rawQuery)
    AUTOMATION_SAY.find(text)?.let { match ->
        val phrase = match.groupValues[1].trim().trim('«', '»', '"', '\'', '“', '”', ' ', '.').trim()
        if (phrase.isNotEmpty()) return phrase.replaceFirstChar { it.uppercase() }
    }
    return if (AUTOMATION_GREET.containsMatchIn(text)) "Салам!" else null
}

/** Признаки вопроса: такую фразу правилом не считаем, её разберёт ИИ. */
/** «Когда пропадёт интернет / отключится вайфай» — события отключения сети нет. */
private val WIFI_LOST = Regex("(?:пропад|отключ|нет)\\p{L}*\\s+(?:\\p{L}+\\s+)?(?:интернет|вайфай|wifi|сет)")

/** Низкий заряд, а не «поставлю на зарядку» и не «полностью зарядится». */
private val LOW_BATTERY = Regex("(?:сядет|разрядит|низк\\p{L}*\\s+заряд|мало\\s+заряд|батаре\\p{L}*\\s+(?:сад|сел|низ|разряж))")

/** «звук 30», «громкость на 40%», «сделай звук 30 процентов». */
private val AUTOMATION_PERCENT = Regex("(?:звук|громкост\\p{L}*)\\D{0,12}?(\\d{1,3})")

private val AUTOMATION_QUESTION = Regex(
    "\\?|(?<!\\p{L})(?:почему|зачем|сколько|что делать|как|ли|можно)(?!\\p{L})"
)

private val SPLIT_VERBS: List<Pair<Regex, String>> = listOf(
    Regex("^по[\\s-]+звони(?=\\s|$)") to "позвони",
    Regex("^на[\\s-]+бери(?=\\s|$)") to "набери",
    Regex("^вы[\\s-]+зови(?=\\s|$)") to "вызови",
    Regex("^на[\\s-]+пиши(?=\\s|$)") to "напиши",
    Regex("^от[\\s-]+крой(?=\\s|$)") to "открой"
)

/** Самая длинная фраза, которую ещё имеет смысл разбирать как быструю команду. */
private const val MAX_COMMAND_WORDS = 18

/**
 * Просьба не делать: «не включай фонарик», «не надо громкость прибавлять», «don't turn on the light».
 * После «не надо» нужен глагол: «мне не надо громко, сделай тише» — обычная команда.
 */
private val NEGATED_COMMAND = Regex(
    "(?<!\\p{L})не\\s+(?:(?:включай|выключай|открывай|закрывай|запускай|звони|набирай|пиши|отправляй|ставь|делай|" +
        "прибавляй|убавляй|увеличивай|уменьшай|переключай|напоминай|буди|создавай)(?:те|ся|тесь)?(?!\\p{L})|" +
        "(?:надо|нужно|стоит)\\s+(?:\\S+\\s+){0,3}?\\S+(?:ть|ти|чь)(?:ся)?(?!\\p{L}))|" +
        "(?<!\\p{L})(?:don['’]?t|do\\s+not)\\s+(?:turn|open|play|set|call|send|start|make|switch)(?!\\p{L})"
)

/**
 * Вопрос о знании или просьба написать текст в начале фразы. Такие фразы
 * не выполняются на телефоне, даже если в них есть «скриншот» или «громкость».
 */
private val KNOWLEDGE_REQUEST = Regex(
    "^(?:а\\s+|и\\s+)?(?:почему|зачем|отчего|что такое|что значит|что означает|кто так\\p{L}+|расскажи|объясни|" +
        "опиши|напиши|сочини|придумай|сколько стоит|где купить|чем отличается|в чем разница|в чём разница|" +
        "правда ли|можно ли|стоит ли|как (?:сделать|работает|работают|правильно|устроен\\p{L}*|называется|выбрать|" +
        "понять|починить|настроить|включить|выключить|поменять|изменить|узнать|использовать|убрать|сохранить|" +
        "можно|лучше|часто|долго))(?!\\p{L})"
)

/** Ответ на «забудь …» — и когда удалить память вздумал ИИ. */
internal const val MEMORY_IS_NOT_DELETED =
    "Я ничего не удаляю из памяти: ни сам, ни по просьбе. Могу не вспоминать что-то одно: скажите, например, " +
        "«забудь мой адрес». Удалить можно только вручную в приложении: раздел «Я», «Приватность»."

private val ERASE_MEMORY = Regex(
    "^(?:омни,?\\s+)?(?:пожалуйста,?\\s+)?(?:удали|сотри|очисти|обнули|сбрось|убери)(?:те)?(?!\\p{L}).*" +
        "(?<!\\p{L})(?:памят\\p{L}*|воспоминани\\p{L}*|(?:помнишь|знаешь|запомнил\\p{L}*)" +
        "(?=.*(?:обо мне|про меня)|$)|(?:обо мне|про меня)(?!\\p{L}))"
)

/** Память телефона, а не OMNIX: «очисти память телефона», «удали фото из памяти». */
private val DEVICE_MEMORY = Regex(
    "(?<!\\p{L})(?:телефон|устройств|смартфон|карт[ыеуа]|флеш|компьютер|ноутбук|кэш|кеш|фото|видео|файл|приложени|" +
        "заметк|сообщени|письм|контакт|напоминани|будильник|событи|встреч|пост|запис)\\p{L}*"
)

private val FORGET_LEADING = Regex("^(?:что у меня|мою|мой)\\s+")
private val FORGET_NOT_A_TARGET = setOf(
    "это", "неважно", "не важно", "забей", "мне", "меня", "нем", "ней", "них",
    "it", "that", "this", "me", "him", "her", "them", "bu", "muny", "ony", "bunu", "onu", "gitsin", "meni"
)

private val BRIEFING_PHRASES = setOf(
    "что нового", "что нового у меня", "сводка", "сводка дня", "дай сводку", "утренняя сводка", "вечерняя сводка"
)

private val VOLUME_WORD = Regex("(?<!\\p{L})(?:громкост\\p{L}*|громче|погромче|тише|потише)(?!\\p{L})")
private val VOLUME_ASK = Regex(
    "^(?:а\\s+)?(?:какая|какой|сколько|насколько|узнай|проверь|скажи|покажи)(?!\\p{L}).*громкост|" +
        "^громкост\\p{L}*(?:\\s+(?:телефона|звука|сейчас|какая|сколько))*$"
)
/** «громкость 30», «звук на 40»: без слова «процентов» раньше просто делало громче. */
private val VOLUME_NUMBER = Regex("(?:громкост\\p{L}*|звук)\\s+(?:\\p{L}+\\s+){0,2}(\\d{1,3})$")
/** «громкость ноль», «звук на половину», «громкость на минимум» (минимум — ещё слышно). */
private val VOLUME_NAMED = listOf(
    Regex("(?<!\\p{L})(?:ноль|нол[яею]|нул[яею]|нулев\\p{L}+)(?!\\p{L})") to 0,
    Regex("(?<!\\p{L})(?:на|до) минимум\\p{L}*") to 10,
    Regex("(?<!\\p{L})(?:на|до) (?:половин|середин)\\p{L}*|(?<!\\p{L})наполовину(?!\\p{L})") to 50
)
private val VOLUME_DOWN_WORD = Regex("тише|убав|сбав|уменьш|сниз|пониз|(?<!\\p{L})(?:ниже|пониже)(?!\\p{L})")
private val VOLUME_UP_WORD = Regex(
    "громче|прибав|добав|увелич|подними|повысь|(?<!\\p{L})(?:выше|повыше|верни|включи)(?!\\p{L})"
)
private val VOLUME_STEP_WORD = Regex("прибав|добав|убав|увелич|уменьш|громче|тише")
private val MUTE_WORD = Regex("(?<!\\p{L})(?:мут|замуть|без звука)(?!\\p{L})")
private val SOUND_VERB = Regex(
    "(?<!\\p{L})(?:сделай|выключи|включи|отключи|верни|убери|прибавь|убавь|уменьши|увеличь|поставь|установи)(?!\\p{L})"
)
private val SHADE_WORD = Regex("(?<!\\p{L})(?:ярче|поярче|темнее|потемнее)(?!\\p{L})")

private val BATTERY_ASK = listOf(
    "сколько", "какой заряд", "какая батаре", "уровень", "проверь", "покажи", "скажи", "осталось", "процент"
)
private val BATTERY_NOT_PHONE = listOf("отоплен", "машин", "авто", "стоит", "купить", "наушник")

private val OWN_DEVICE = listOf("телефон", "устройств", "смартфон", "у меня", "мой", "моего")

private val SCREEN_TEXT_QUESTION = Regex("что (?:тут |здесь |там )?написано(?: на экране)?$|что написано на экране")

private val TG_WORD = Regex("(?<!\\p{L})(?:тг|tg)(?!\\p{L})")
private val MAPS_WORD = Regex("(?<!\\p{L})карт(?:ы|у|ах|ам)?(?!\\p{L})")

/** Разговор о предмете: вопрос «что это», совет о покупке, оценка. */
private val ABOUT_A_THING = Regex(
    "(?<!\\p{L})(?:это что|что это|что делать|как настроить|какие|какой лучше|лучший|лучшая|лучшие|хороший|купить|куплю|" +
        "бесплатно|вредн\\p{L}*|полезн\\p{L}*|нужен ли|нужна ли|нужно ли|где|почему|не работает|не видит|" +
        "не сохраня\\p{L}*|не проходит|не включа\\p{L}*|не грузит|сломал\\p{L}*|медленн\\p{L}*|пропал\\p{L}*|" +
        "глючит|тормозит|мерцает)(?!\\p{L})|(?<!\\p{L})(?<!есть )ли(?!\\p{L})"
)

private val CYRILLIC: Set<Char> = ('а'..'я').toSet() + 'ё'

/** «погода в доме», «погода сегодня прекрасная!» — не вопрос о погоде. */
private val WEATHER_NOT_A_PLACE = Regex(
    "погод\\p{L}*\\s+(?:в|во)\\s+(?:доме|семье|мире|душе|голове|отношениях)(?!\\p{L})|" +
        "(?<!\\p{L})(?:прекрасн|чудесн|отличн|ужасн|замечательн|классн|мерзк|солнечн)\\p{L}*|" +
        "(?<!\\p{L})(?:was|yesterday|вчера\\s+был\\p{L}*)(?!\\p{L})"
)

private val DND_VERB = Regex("(?<!\\p{L})(?:включи|выключи|отключи|поставь|активируй|сними|убери)(?!\\p{L})")

/** «срочно позвони …», «пожалуйста, позвони …»: слово перед глаголом звонка. */
private val CALL_LEADING_FILLER = Regex("^(?:(?:срочно|пожалуйста|быстро|please)[,\\s]+)+(?=(?:позвони|набери|вызови)(?!\\p{L}))")
private val CALL_VERB = Regex("^(?:позвони|набери|вызови)(?!\\p{L})")
private val NOT_A_CONTACT = Regex(
    "(?<!\\p{L})(?:воды|воду|ванну|такси|скорую|полицию|лифт|мастера|врача на дом|текст|номер|вес|скорость|очки|баллы|" +
        "до|в|на|мне|меня|нам|себе|когда-нибудь|шучу)(?!\\p{L})"
)
private const val MAX_CONTACT_WORDS = 3
private const val SHORT_VOLUME_WORDS = 3

private val BATTERY_BARE = setOf("заряд", "батарея", "заряд батареи", "батарея телефона", "мой заряд", "аккумулятор")

private val SCREENSHOT_WORD = Regex("(?<!\\p{L})(?:скриншот\\p{L}*|скрин|заскрин\\p{L}*)(?!\\p{L})|снимок экрана")
private val BLUETOOTH_WORD = Regex("блютуз|блютус|bluetooth")

/** Приложения сверх основного списка — те же слова, что в AppMatchCascade. */
private val EXTRA_APPS: Map<String, Regex> = mapOf(
    "instagram" to "instagram|инстаграмм?|инсту|инста",
    "tiktok" to "tiktok|тикток|тик ток",
    "imo" to "imo|имо",
    "viber" to "viber|вайбер",
    "gallery" to "галерею|галерея|gallery",
    "playstore" to "плей ?маркет|play ?store|плей стор",
    "notes" to "заметки",
    "calendar" to "календарь",
    "contacts" to "контакты"
).mapValues { (_, words) -> Regex("(?<!\\p{L})(?:$words)(?!\\p{L})") }

private val BARE_TIME_QUESTIONS = setOf(
    "время", "дата", "который час", "день недели", "скажи время", "подскажи время", "скажи который час",
    "сколько время"
)

/** «как будет спасибо по-турецки», «как сказать доброе утро на английском». */
private val HOW_TO_SAY = Regex("^как (?:будет|сказать|говорят|по-\\p{L}+ будет)\\s+(.+?)\\s+(?:по-\\p{L}+|на \\p{L}+ском|на \\p{L}+ий)$")

/** Вопрос о погоде без слова «погода»: «будет ли дождь завтра», «нужен ли зонт». */
private val WEATHER_ASK = Regex(
    "(?:будет|пойд[её]т|ожидается|обещают)\\s+ли\\s+(?:сегодня\\s+|завтра\\s+)?(?:дождь|снег|гроза|ветер|жара)|" +
        "нуж(?:ен|но)\\s+ли\\s+(?:брать\\s+)?зонт|сколько\\s+градусов\\s+(?:на\\s+улице|сейчас|сегодня|завтра)|" +
        "(?:холодно|жарко|тепло)\\s+ли\\s+(?:на\\s+улице|сегодня|завтра)"
)

private val FLASHLIGHT_WORD = Regex("(?<!\\p{L})фонар(?:ик|ь)\\p{L}*")
private val TOO_BRIGHT = Regex("^(?:экран\\s+)?слишком\\s+ярк\\p{L}*(?:\\s+экран)?$")
private val TOO_DARK = Regex("^(?:экран\\s+)?слишком\\s+т[её]мн\\p{L}*(?:\\s+экран)?$|^(?:экран\\s+)?плохо\\s+видно$")

/** «проложи маршрут до …», «как доехать до …», «отвези меня в …». */
private val NAVIGATION_START = Regex(
    "^(?:навигатор\\s+(?:в|до)|маршрут\\s+(?:в|до)|поехали\\s+(?:в|до)|проложи\\s+маршрут\\s+(?:до|в)|" +
        "как\\s+(?:доехать|добраться|проехать)\\s+(?:до|в)|отвези\\s+меня(?:\\s+(?:в|до|на))?|вези\\s+меня(?:\\s+(?:в|до|на))?)(?=\\s|$)"
)

private val VOLUME_NOT_DEVICE = Regex("(?<!\\p{L})(?:голос\\p{L}*|видео|запис\\p{L}*|красивее|чище)(?!\\p{L})")
private val PERCENT_LEFT = Regex("^сколько\\s+(?:у\\s+меня\\s+|у\\s+телефона\\s+)?процентов(?:\\s+осталось)?$")
