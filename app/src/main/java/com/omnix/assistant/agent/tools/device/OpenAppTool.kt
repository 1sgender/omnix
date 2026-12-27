package com.omnix.assistant.agent.tools.device

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.omnix.assistant.agent.apps.AppResolution
import com.omnix.assistant.agent.apps.AppResolver
import com.omnix.assistant.agent.apps.AppSearch
import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.DeviceCapability
import com.omnix.assistant.agent.capability.OmniCapability
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Open App Tool v0.2.
 *
 * Разрешение имени приложения вынесено в [AppResolver]:
 * normalize → exact → alias → fuzzy → package name.
 *
 * Честные состояния вместо прежнего «открыл магазин = success»:
 *  - приложение найдено и запущено       → SUCCESS
 *  - приложение известно, но не стоит    → FAILURE (APP_NOT_INSTALLED) + предложение установить
 *  - несколько похожих кандидатов        → FAILURE (AMBIGUOUS) с уточняющим вопросом
 *  - совпадений нет                      → FAILURE (APP_UNKNOWN)
 *
 * Единый контракт: публичного API «приложение в фокусе» без специального
 * доступа НЕТ, поэтому verify() — pass-through; формулировка результата —
 * сделанное действие («Открываю…»), а не результат («Открыл»).
 */
@Singleton
class OpenAppTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appResolver: AppResolver
) : CapabilityAwareTool {

    private val launcher = ScreenLauncher(context)
    private val executor = launcher.executor

    override val toolId: String = "device.open_app"
    override val description: String = "Открывает установленное приложение на телефоне по названию (Telegram, YouTube, WhatsApp, Камера, Chrome, Карты, Настройки); " +
        "в YouTube и Chrome сразу ищет то, что назвал пользователь (search)"
    override val category: ToolCategory = ToolCategory.DEVICE
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true
    override val mayDiscloseUserContentExternally: Boolean = true
    override val requiresForeground: Boolean = true
    override val executionTimeoutMs: Long = BackgroundLaunchPolicy.BUDGET_MS

    override val capabilityContract = ToolCapabilityContract(
        capabilities = setOf(DeviceCapability.OPEN_APP),
        dangerLevel = DangerLevel.LOW
    )
    override val capability: OmniCapability = OmniCapability.Apps

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("app_name") {
                put("type", "string")
                put("description", "Название приложения так, как его назвал пользователь: telegram, ютуб, whatsapp, камера, карты, настройки")
            }
            putJsonObject("search") {
                put("type", "string")
                put("description", "Что найти внутри приложения. Только для YouTube и Chrome; не просили искать — не указывай")
            }
        }
        put("required", buildJsonArray { add("app_name") })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val rawName = arguments["app_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rawName.isEmpty()) {
            return ToolExecutionResult.failure("Не указано название приложения", "MISSING_PARAM")
        }

        val search = arguments["search"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        return when (val resolution = appResolver.resolve(rawName)) {
            is AppResolution.Resolved -> launch(resolution, rawName, search)

            is AppResolution.NotInstalled -> ToolExecutionResult.failure(
                summary = "Приложение «$rawName» не установлено на устройстве",
                error = "APP_NOT_INSTALLED"
            ).copy(
                data = buildJsonObject {
                    put("query", rawName)
                    resolution.knownPackage?.let { put("expected_package", it) }
                }
            )

            is AppResolution.Ambiguous -> ToolExecutionResult.failure(
                summary = "Нашёл несколько подходящих приложений: " +
                    resolution.candidates.joinToString(", ") { it.label } +
                    ". Какое именно открыть?",
                error = "AMBIGUOUS_APP"
            ).copy(
                data = buildJsonObject {
                    put("query", rawName)
                    put("candidates", buildJsonArray {
                        resolution.candidates.forEach { candidate ->
                            add(buildJsonObject {
                                put("label", candidate.label)
                                put("package", candidate.packageName)
                            })
                        }
                    })
                }
            )

            is AppResolution.Unknown -> ToolExecutionResult.failure(
                summary = "Не нашёл приложение «$rawName» среди установленных",
                error = "APP_UNKNOWN"
            )
        }
    }

    private suspend fun launch(resolution: AppResolution.Resolved, rawName: String, search: String?): ToolExecutionResult {
        // Системные экраны (настройки, камера) открываются через action, а не launch intent.
        appResolver.systemActions[resolution.packageName]?.let { action ->
            val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            val screen = intent.resolveActivity(context.packageManager)
                ?: return ToolExecutionResult.failure(
                    summary = "Системный экран «$rawName» недоступен на этом устройстве",
                    error = "SYSTEM_SCREEN_UNAVAILABLE"
                )
            return when (executor.launch(intent, rawName)) {
                BackgroundLaunchExecutor.Result.Started -> ToolExecutionResult.success(
                    summary = "Открываю ${opened(rawName)}",
                    data = buildJsonObject {
                        put("action", action)
                        // По нему следующий шаг ждёт, пока экран откроется, а не листает прежний.
                        put("package", screen.packageName)
                    }
                )
                BackgroundLaunchExecutor.Result.Blocked -> launcher.blocked(rawName, intent)
                BackgroundLaunchExecutor.Result.NotFound ->
                    ToolExecutionResult.failure("Не удалось открыть $rawName", "ACTIVITY_NOT_FOUND")
                BackgroundLaunchExecutor.Result.Denied ->
                    ToolExecutionResult.failure("Система запретила открыть $rawName", "LAUNCH_DENIED")
            }
        }

        val link = search?.let { AppSearch.link(resolution.packageName, it) }
        val launchIntent = link?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)).setPackage(resolution.packageName) }
            ?: context.packageManager.getLaunchIntentForPackage(resolution.packageName)
            ?: return ToolExecutionResult.failure(
                summary = "У приложения «${resolution.label}» нет экрана запуска",
                error = "NO_LAUNCH_INTENT"
            )

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return when (executor.launch(launchIntent, resolution.label)) {
            BackgroundLaunchExecutor.Result.Started -> ToolExecutionResult.success(
                summary = when {
                    search == null -> "Открываю ${opened(resolution.label)}"
                    link != null -> "Ищу «$search» в ${resolution.label}"
                    resolution.packageName in appResolver.knownPackages("gallery") ->
                        "Открываю ${opened(resolution.label)}. Сами фотографии я не вижу, выберите нужную там"
                    else -> "Открываю ${opened(resolution.label)}. Искать внутри я не умею"
                },
                data = buildJsonObject {
                    put("package", resolution.packageName)
                    put("label", resolution.label)
                    put("matched_by", resolution.matchedBy.name)
                    put("searched", link != null)
                }
            )
            BackgroundLaunchExecutor.Result.Blocked -> launcher.blocked(resolution.label, launchIntent)
            BackgroundLaunchExecutor.Result.NotFound -> ToolExecutionResult.failure(
                summary = "Не удалось запустить ${resolution.label}",
                error = "ACTIVITY_NOT_FOUND"
            )
            BackgroundLaunchExecutor.Result.Denied -> ToolExecutionResult.failure(
                summary = "Система запретила запуск ${resolution.label}",
                error = "LAUNCH_DENIED"
            )
        }
    }

    /** «Открываю Галерея» → «Открываю Галерею»: названия системных приложений склоняются. */
    private fun opened(label: String): String = ACCUSATIVE[label] ?: label

    /** Предлагает установить приложение — вызывается явно, а не молча вместо запуска. */
    fun openStoreFor(query: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$query")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) return false
        return try {
            context.startActivity(intent)
            true
        } catch (_: android.content.ActivityNotFoundException) {
            false
        }
    }

    private companion object {
        val ACCUSATIVE = mapOf(
            "Галерея" to "Галерею", "Камера" to "Камеру", "Музыка" to "Музыку", "Погода" to "Погоду", "Почта" to "Почту",
            "camera" to "камеру", "settings" to "настройки"
        )
    }
}
