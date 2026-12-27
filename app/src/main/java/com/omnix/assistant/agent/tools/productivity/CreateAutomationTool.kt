package com.omnix.assistant.agent.tools.productivity

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.omnix.assistant.R
import com.omnix.assistant.agent.automation.engine.AutomationLimitReachedException
import com.omnix.assistant.agent.automation.engine.PersonalAutomationEngine
import com.omnix.assistant.agent.automation.model.AutomationReadback
import com.omnix.assistant.agent.automation.model.AutomationTriggerType
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.registry.ToolRegistry
import com.omnix.assistant.core.license.ClientPlanGate
import com.omnix.assistant.core.permission.UserActionNotifier
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class CreateAutomationTool @Inject constructor(
    private val automationEngineProvider: Provider<PersonalAutomationEngine>,
    private val toolRegistryProvider: Provider<ToolRegistry>,
    @ApplicationContext private val context: Context
) : OmniTool {

    override val toolId: String = "productivity.create_automation"
    override val description: String =
        "Создаёт сценарий (его же зовут протоколом): когда случится событие (подключение или отключение наушников, Wi-Fi, низкий заряд, " +
            "время каждый день) — OMNIX сам выполнит действие. Если пользователь не назвал событие или " +
            "действие — НЕ выдумывай, переспроси. Действия: voice.say (сказать фразу), media.control " +
            "(play/pause/next/previous), media.play_search (включить песню, query), device.volume (percent), " +
            "device.brightness, device.flashlight (enabled), device.dnd (enabled), device.open_app (app_name), " +
            "location.navigation (destination), productivity.ear_briefing, productivity.alarm_timer, " +
            "intelligence.weather, system.time, system.battery, memory.remember, communication.call / " +
            "communication.sms (только после подтверждения в уведомлении). Нельзя: включать Wi-Fi и Bluetooth, " +
            "нажимать в чужих приложениях, удалять память."
    override val category: ToolCategory = ToolCategory.PRODUCTIVITY
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("name") {
                put("type", "string")
                put("description", "Короткое название сценария (например: Приветствие с наушниками)")
            }
            putJsonObject("trigger_type") {
                put("type", "string")
                put("description", "Событие: HEADPHONES_CONNECTED, HEADPHONES_DISCONNECTED, BATTERY_LOW, WIFI_CONNECTED, TIME_SCHEDULE")
            }
            putJsonObject("trigger_param") {
                put("type", "string")
                put("description", "Для TIME_SCHEDULE — время '07:00'")
            }
            putJsonObject("tool_action") {
                put("type", "string")
                put(
                    "description",
                    "Действие (идентификатор инструмента из описания). Чтобы просто произнести фразу — voice.say, " +
                        "фраза в voice_announcement"
                )
            }
            putJsonObject("action_params") {
                put("type", "object")
                put("description", "Параметры действия, например {\"app_name\":\"telegram\"} или {\"percent\":40}")
            }
            putJsonObject("voice_announcement") {
                put("type", "string")
                put(
                    "description",
                    "Только если пользователь сам попросил что-то сказать (для voice.say — сама фраза, например " +
                        "«Сэр, салам»). Не пиши «Автоматизация выполнена»: OMNIX сам озвучит результат"
                )
            }
        }
        put("required", buildJsonArray {
            add("trigger_type")
        })
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "ReturnCount")
    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        // Незнакомое событие не подменяем «наушниками»: «когда отключится Wi-Fi» или «на зарядку»
        // раньше молча сохранялись как сценарий про наушники (аудит 13.12).
        val triggerType = parseTrigger(arguments["trigger_type"]?.jsonPrimitive?.contentOrNull.orEmpty())
            ?: return ToolExecutionResult.failure(
                "Такое событие я пока не замечаю. Могу: подключение или отключение наушников, " +
                    "подключение к Wi-Fi, низкий заряд, время.",
                "MISSING_PARAM"
            )

        val rawTriggerParam = arguments["trigger_param"]?.jsonPrimitive?.contentOrNull ?: ""
        // Расписание сработает только при каноническом «HH:MM»: «7:00» от ИИ
        // раньше сохранялось как есть и правило молча не срабатывало никогда.
        val triggerParam = if (triggerType == AutomationTriggerType.TIME_SCHEDULE) {
            normalizeTime(rawTriggerParam) ?: return ToolExecutionResult.failure(
                "Не понял время. Скажите, например, «в 07:30».",
                "MISSING_PARAM"
            )
        } else {
            rawTriggerParam
        }

        val spoken = arguments["voice_announcement"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .takeUnless { AutomationReadback.isGenericAnnouncement(it) }.orEmpty()
        val rawParams = runCatching { arguments["action_params"]?.jsonObject }.getOrNull()
        val rawAction = arguments["tool_action"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val isSay = isSayAction(rawAction) || (rawAction.isEmpty() && spoken.isNotEmpty())
        val whenText = AutomationReadback.whenText(triggerType, triggerParam)
        // Действие не названо — переспрашиваем, а не подставляем «следующий трек»,
        // как раньше: сценарий должен делать то, что человек имел в виду.
        if (rawAction.isEmpty() && !isSay) {
            return ToolExecutionResult.failure(
                "Что сделать, $whenText? Например: сказать фразу, включить музыку, поставить громкость 40, " +
                    "открыть приложение, рассказать погоду.",
                "MISSING_PARAM"
            )
        }
        val sayText = spoken.ifEmpty {
            rawParams?.get(PersonalAutomationEngine.SAY_TEXT)?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        }
        if (isSay && sayText.isEmpty()) {
            return ToolExecutionResult.failure("Какую фразу сказать, $whenText?", "MISSING_PARAM")
        }
        val toolAction = if (isSay) PersonalAutomationEngine.SAY_ACTION else rawAction
        val actionParams = if (isSay) {
            buildJsonObject { put(PersonalAutomationEngine.SAY_TEXT, sayText) }
        } else {
            completeParams(toolAction, rawParams ?: JsonObject(emptyMap()))
        }
        if (!isSay) {
            val tool = toolRegistryProvider.get().getTool(toolAction)
            problemWith(toolAction, actionParams, tool?.let { requiredOf(it.parametersSchema) })?.let { problem ->
                return ToolExecutionResult.failure(problem, "AUTOMATION_UNSUPPORTED")
            }
        }
        val sentence = AutomationReadback.sentence(triggerType, triggerParam, toolAction, actionParams)
        val name = arguments["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: sentence.replaceFirstChar { it.uppercase() }
        val announcement = if (isSay) sayText else spoken

        return try {
            val call = ToolCall(toolId = toolAction, arguments = actionParams)
            val engine = automationEngineProvider.get()
            engine.createAutomationRule(
                name = name,
                triggerType = triggerType,
                triggerParam = triggerParam,
                actions = listOf(call),
                voiceAnnouncement = announcement
            )
            // Читаем сценарий вслух — человек сразу слышит, правильно ли понято.
            val notes = buildList {
                if (toolAction in AutomationReadback.CONFIRMED_ACTIONS) {
                    add("Перед этим пришлю уведомление — нажмите «Подтвердить».")
                    // Без уведомлений подтверждение некуда прислать: сценарий молча не сработал бы.
                    if (!notificationsAllowed()) {
                        add("Сейчас уведомления OMNIX выключены — разрешите их, иначе я не смогу спросить.")
                        requestPermission(PERMISSION_POST_NOTIFICATIONS, Build.VERSION_CODES.TIRAMISU)
                    }
                }
                // Без «Устройств поблизости» Android не сообщает о подключении Bluetooth-наушников.
                if ((triggerType == AutomationTriggerType.HEADPHONES_CONNECTED ||
                        triggerType == AutomationTriggerType.HEADPHONES_DISCONNECTED) &&
                    !bluetoothEventsAllowed()
                ) {
                    add("Чтобы замечать Bluetooth-наушники, разрешите OMNIX доступ к устройствам поблизости.")
                    requestPermission(PERMISSION_BLUETOOTH_CONNECT, Build.VERSION_CODES.S)
                }
                if (toolAction == "device.dnd" && !dndAccessGranted()) {
                    add("Чтобы менять «Не беспокоить», дайте OMNIX доступ — я прислал уведомление со ссылкой.")
                    askDndAccess()
                }
                if (triggerType != AutomationTriggerType.TIME_SCHEDULE &&
                    triggerType != AutomationTriggerType.HEADPHONES_CONNECTED &&
                    triggerType != AutomationTriggerType.HEADPHONES_DISCONNECTED
                ) {
                    add("Это событие я замечаю, пока включено фоновое прослушивание OMNIX.")
                }
            }
            ToolExecutionResult.success(
                summary = (listOf("Готово. Понял так: $sentence.") + notes).joinToString(" "),
                data = buildJsonObject {
                    put("name", name)
                    put("trigger", triggerType.name)
                    put("action", toolAction)
                }
            )
        } catch (e: AutomationLimitReachedException) {
            ToolExecutionResult.failure(
                "Своих сценариев на вашем тарифе уже максимум: ${e.max}. " +
                    "Удалите ненужный — например, скажите «удали сценарий про музыку».",
                ClientPlanGate.ERROR_PLAN_LIMIT
            )
        } catch (e: Exception) {
            ToolExecutionResult.failure("Не удалось создать сценарий: ${e.localizedMessage}", "AUTOMATION_ERROR")
        }
    }

    private fun notificationsAllowed(): Boolean =
        androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun bluetoothEventsAllowed(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                PERMISSION_BLUETOOTH_CONNECT
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun requestPermission(permission: String, sinceSdk: Int) {
        if (Build.VERSION.SDK_INT >= sinceSdk) {
            com.omnix.assistant.core.permission.PermissionPrompts.request(listOf(permission), key = "protocol:$permission")
        }
    }

    private fun dndAccessGranted(): Boolean =
        context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true

    private fun askDndAccess() {
        UserActionNotifier.show(
            context = context,
            channelId = "omnix_protocols",
            channelName = context.getString(R.string.omnix_protocol_notif_channel),
            notificationId = DND_NOTIFICATION_ID,
            title = "Доступ к «Не беспокоить»",
            text = "Сценарию нужно разрешение менять режим «Не беспокоить». Нажмите и включите OMNIX.",
            open = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        )
    }

    companion object {
        private const val DND_NOTIFICATION_ID = 0x4A1D

        // Строками, а не Manifest.permission.*: константы новее minSdk 29 (lint InlinedApi).
        private const val PERMISSION_POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
        private const val PERMISSION_BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"

        /** Действия, которые в сценарии невозможны, — с честной причиной. */
        private val NOT_FOR_SCENARIOS = mapOf(
            "device.wifi" to "Включать и выключать Wi-Fi Android не разрешает приложениям — сценарий смог бы только открыть настройки.",
            "device.bluetooth" to "Включать и выключать Bluetooth Android не разрешает приложениям — сценарий смог бы только открыть настройки.",
            "accessibility.ui_click" to "Нажимать кнопки в чужих приложениях сценарий не может: рядом может не быть вас.",
            "accessibility.screen_steps" to "Нажимать кнопки в чужих приложениях сценарий не может: рядом может не быть вас.",
            "accessibility.type_text" to "Вводить текст в чужих приложениях сценарий не может: рядом может не быть вас.",
            "accessibility.screen_reader" to "Читать чужой экран сценарий не может: рядом может не быть вас.",
            "intelligence.vision" to "Камера и экран в сценарии недоступны.",
            "memory.forget" to "Память удаляют только вручную в приложении.",
            "productivity.create_automation" to "Сценарий не может создавать другие сценарии."
        )

        private val PARAM_HINTS = mapOf(
            "app_name" to "какое приложение открыть",
            "recipient" to "кому",
            "message" to "текст сообщения",
            "query" to "что именно",
            "destination" to "куда ехать",
            "text" to "текст",
            "title" to "название",
            "type" to "будильник или таймер",
            "value" to "время или значение",
            "enabled" to "включить или выключить",
            "action" to "что именно сделать",
            "key" to "что запомнить",
            "name" to "имя"
        )

        /**
         * Почему действие не подойдёт сценарию; null — подходит. [required] — обязательные
         * параметры инструмента; null — такого инструмента нет.
         */
        internal fun problemWith(toolId: String, params: JsonObject, required: List<String>?): String? {
            NOT_FOR_SCENARIOS[toolId]?.let { return it }
            if (required == null) {
                return "Такого действия у меня нет. В сценарии я могу: сказать фразу, включить музыку или песню, " +
                    "громкость, яркость, фонарик, «Не беспокоить», открыть приложение, маршрут, брифинг, будильник, " +
                    "погоду, время, заряд, позвонить или написать SMS после подтверждения."
            }
            val missing = required.filter { key ->
                val value = params[key] ?: return@filter true
                (value as? JsonPrimitive)?.contentOrNull?.isBlank() == true
            }
            if (missing.isNotEmpty()) {
                return "Не хватает: ${missing.joinToString { PARAM_HINTS[it] ?: it }}. Скажите сценарий целиком, " +
                    "например: «когда подключу наушники — открой Telegram»."
            }
            return null
        }

        /**
         * Очевидное дополняем сами, а не отказываем: «громкость 40» без action — это set,
         * «включи музыку» — play, «фонарик» / «не беспокоить» без флага — включить.
         */
        internal fun completeParams(toolId: String, params: JsonObject): JsonObject {
            fun with(key: String, value: JsonPrimitive) = JsonObject(params + (key to value))
            return when {
                toolId == "media.control" && "action" !in params -> with("action", JsonPrimitive("play"))
                toolId == "device.volume" && "action" !in params && "percent" in params -> with("action", JsonPrimitive("set"))
                (toolId == "device.flashlight" || toolId == "device.dnd") && "enabled" !in params ->
                    with("enabled", JsonPrimitive(true))
                else -> params
            }
        }

        internal fun requiredOf(schema: JsonObject): List<String> =
            runCatching { schema["required"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } }
                .getOrNull().orEmpty()

        private val SAY_ACTIONS = setOf("voice.say", "say", "speak", "tts", "tts.speak", "voice.speak", "speech.say")

        /** ИИ называет действие «сказать» по-разному — всё это одно действие voice.say. */
        internal fun isSayAction(raw: String): Boolean = raw.lowercase() in SAY_ACTIONS

        private val CLOCK = Regex("^(\\d{1,2})(?:[:.\\s](\\d{2}))?$")
        private const val MAX_HOUR = 23
        private const val MAX_MINUTE = 59

        /**
         * Тип триггера из ответа ИИ или роутера. «Отключение» проверяется раньше
         * «наушников»: строка HEADPHONES_DISCONNECTED содержит и то и другое, и раньше
         * правило «сняли наушники — пауза» записывалось как «надели — играть».
         */
        /** Событие сценария или null, если такого события OMNIX не замечает. */
        internal fun parseTrigger(raw: String): AutomationTriggerType? {
            val trigger = raw.trim().uppercase()
            AutomationTriggerType.entries
                .firstOrNull { it.name == trigger && it != AutomationTriggerType.VOICE_MACRO }
                ?.let { return it }
            val off = trigger.contains("DISCONNECT") || trigger.contains("ОТКЛЮЧ") ||
                trigger.contains("СНЯ") || trigger.contains("ПРОПАД")
            val headphones = trigger.contains("HEADPHONE") || trigger.contains("НАУШНИК") || trigger.contains("ГАРНИТУР")
            val wifi = trigger.contains("WIFI") || trigger.contains("WI-FI") || trigger.contains("ВАЙФА") ||
                trigger.contains("ИНТЕРНЕТ")
            val lowBattery = trigger.contains("BATTERY_LOW") || trigger.contains("LOW_BATTERY") ||
                trigger.contains("РАЗРЯД") || trigger.contains("СЯДЕТ") || trigger.contains("НИЗК")
            return when {
                trigger.contains("TIME") || trigger.contains("ВРЕМ") || trigger.contains("РАСПИСАН") ->
                    AutomationTriggerType.TIME_SCHEDULE
                headphones && off -> AutomationTriggerType.HEADPHONES_DISCONNECTED
                headphones -> AutomationTriggerType.HEADPHONES_CONNECTED
                // Отключения Wi-Fi и зарядки события нет — не превращаем их в другие.
                wifi && !off -> AutomationTriggerType.WIFI_CONNECTED
                lowBattery -> AutomationTriggerType.BATTERY_LOW
                else -> null
            }
        }

        /** «7:00», «7.00», «7», «07 30» → «07:00» / «07:30»; непонятное время → null. */
        internal fun normalizeTime(raw: String): String? {
            val match = CLOCK.matchEntire(raw.trim()) ?: return null
            val hour = match.groupValues[1].toInt()
            val minute = match.groupValues[2].ifEmpty { "0" }.toInt()
            if (hour > MAX_HOUR || minute > MAX_MINUTE) return null
            return hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0')
        }
    }
}
