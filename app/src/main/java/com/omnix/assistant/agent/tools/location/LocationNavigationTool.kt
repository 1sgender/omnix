package com.omnix.assistant.agent.tools.location

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.OmniCapability
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.device.BackgroundLaunchPolicy
import com.omnix.assistant.agent.tools.device.ScreenLauncher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.*
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocationNavigationTool @Inject constructor(
    @ApplicationContext private val context: Context
) : CapabilityAwareTool {

    override val toolId: String = "location.navigation"
    override val description: String = "Запускает навигатор по адресу или координатам в Google Maps или Яндекс Картах"
    override val category: ToolCategory = ToolCategory.DEVICE
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = false
    override val requiresForeground: Boolean = true
    override val executionTimeoutMs: Long = BackgroundLaunchPolicy.BUDGET_MS

    // Открытие карт не требует разрешения на локацию (её запрашивает само
    // навигационное приложение), поэтому листовых гейтов нет — группа
    // объявлена для Android Capability Layer и дисконери.
    override val capabilityContract = ToolCapabilityContract(
        capabilities = emptySet(),
        dangerLevel = DangerLevel.LOW
    )
    override val capability: OmniCapability = OmniCapability.Location

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("destination") {
                put("type", "string")
                put("description", "Адрес или место назначения (например: Красная Площадь, Аэропорт, Улица Пушкина 10)")
            }
        }
        put("required", buildJsonArray { add("destination") })
    }

    private val launcher = ScreenLauncher(context)

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val dest = arguments["destination"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (dest.isEmpty()) {
            return ToolExecutionResult.failure("Укажите место назначения", "MISSING_DESTINATION")
        }

        val encoded = URLEncoder.encode(dest, "UTF-8")
        val navUri = Uri.parse("google.navigation:q=$encoded")
        val mapIntent = Intent(Intent.ACTION_VIEW, navUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        // Проверяем наличие карт или открываем браузер
        val finalIntent = if (mapIntent.resolveActivity(context.packageManager) != null) {
            mapIntent
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$encoded")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        // Через общий запуск: из протокола («когда сяду в машину — маршрут домой») прямой
        // startActivity Android отбрасывал, а ответ был «Маршрут построен».
        return launcher.open(finalIntent, "навигатор") {
            ToolExecutionResult.success("Открываю маршрут до $dest", actionRequiresUser = true)
        }
    }
}
