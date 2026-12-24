package com.omnix.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class PrivacyArchitectureTest {
    @Test
    fun `all production cloud entry points retain a privacy gate`() {
        val root = repositoryRoot()
        val serverFiles = kotlinFiles(root.resolve("server/src/main/kotlin"))
        val appFiles = kotlinFiles(root.resolve("app/src/main/java"))

        val providerManagerCallers = serverFiles.filter {
            Files.readString(it).contains("providerManager.execute(")
        }.map { root.relativize(it).toString() }
        assertEquals(
            listOf("server/src/main/kotlin/com/omnix/server/router/AiRouter.kt"),
            providerManagerCallers
        )

        // Любой вызов, как бы ни называлось поле: иначе новый вход в облако в список не попадёт.
        val repositoryCloudCallers = appFiles.filter {
            Files.readString(it).contains(".generateResponse(")
        }.map { root.relativize(it).toString() }.sorted()
        assertEquals(
            listOf(
                "app/src/main/java/com/omnix/assistant/agent/decision/ExecutionAdapters.kt",
                "app/src/main/java/com/omnix/assistant/agent/memory/v2/store/CloudRequestInterpreter.kt",
                "app/src/main/java/com/omnix/assistant/agent/messages/autochat/AndroidAutoChat.kt",
                "app/src/main/java/com/omnix/assistant/agent/translator/LiveTranslatorEngine.kt"
            ),
            repositoryCloudCallers
        )

        // Просьбы к памяти несут строки прошлых разговоров: оба выключателя человека должны их останавливать.
        val memoryRequests = Files.readString(
            root.resolve("app/src/main/java/com/omnix/assistant/agent/memory/v2/store/CloudRequestInterpreter.kt")
        )
        assertTrue(memoryRequests.contains("if (choice.current() == AiModelChoice.ON_DEVICE) return null"))
        assertTrue(memoryRequests.contains("if (!settings.current().cloudPersonal) return null"))
        assertTrue(memoryRequests.contains("privacyLevel = PrivacyClassifier.classify(prompt).name"))

        val production = (serverFiles + appFiles).joinToString("\n") { Files.readString(it) }
        assertFalse(production.contains("privacyLevel = \"NORMAL\""))
        assertTrue(
            Files.readString(root.resolve("server/src/main/kotlin/com/omnix/server/api/Dto.kt"))
                .contains("ApiPrivacyLevel = ApiPrivacyLevel.UNKNOWN")
        )
        assertTrue(
            Files.readString(root.resolve("app/src/main/java/com/omnix/assistant/domain/usecases/SendPromptUseCase.kt"))
                .contains("privacyLevel: PrivacyLevel = PrivacyLevel.UNKNOWN")
        )
        // Блокировку внешних инструментов по приватности (privacyBlockForExternalTool,
        // externalPrivacyContext) убрали решением владельца (PR #288).
        // Остаётся структура: один вход в облако на сервере, известный список в приложении,
        // и пометка инструментов, которые могут вынести текст пользователя наружу.
        for (relative in listOf(
            "app/src/main/java/com/omnix/assistant/agent/tools/accessibility/UiTypeTextTool.kt",
            "app/src/main/java/com/omnix/assistant/agent/tools/communication/CallTool.kt",
            "app/src/main/java/com/omnix/assistant/agent/tools/communication/ShareTool.kt",
            "app/src/main/java/com/omnix/assistant/agent/tools/communication/TelegramTool.kt",
            "app/src/main/java/com/omnix/assistant/agent/tools/device/OpenAppTool.kt",
            "app/src/main/java/com/omnix/assistant/agent/tools/productivity/AlarmTimerTool.kt",
            "app/src/main/java/com/omnix/assistant/agent/tools/productivity/CalendarTool.kt"
        )) {
            assertTrue(relative, Files.readString(root.resolve(relative))
                .contains("mayDiscloseUserContentExternally: Boolean = true"))
        }
    }

    @Test
    fun `the policy names the memory size the app really sends`() {
        val root = repositoryRoot()
        val talkMemory = Files.readString(root.resolve("app/src/main/java/com/omnix/assistant/agent/memory/manager/TalkMemory.kt"))
        val chars = Regex("const val CLOUD_CHARS = ([0-9_]+)").find(talkMemory)!!.groupValues[1].replace("_", "")
        for ((name, promise) in listOf(
            "PRIVACY_POLICY.ru.md" to "до $chars символов из памяти",
            "PRIVACY_POLICY.en.md" to "up to $chars characters from the assistant memory"
        )) {
            assertTrue(name, Files.readString(root.resolve("server/src/main/resources/privacy/$name")).contains(promise))
        }
    }

    private fun kotlinFiles(path: Path): List<Path> = Files.walk(path).use { stream ->
        stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }
            .sorted()
            .toList()
    }

    private fun repositoryRoot(): Path {
        var current = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        repeat(5) {
            if (Files.exists(current.resolve("settings.gradle.kts"))) return current
            current = current.parent ?: return@repeat
        }
        error("Repository root not found")
    }
}
