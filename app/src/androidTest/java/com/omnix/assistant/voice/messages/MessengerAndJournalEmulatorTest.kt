package com.omnix.assistant.voice.messages

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.omnix.assistant.agent.decision.ExecutionRequest
import com.omnix.assistant.agent.decision.ExecutionResult
import com.omnix.assistant.agent.decision.RequestSource
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.OmnixNotificationListener
import com.omnix.assistant.di.VoiceFeaturesEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Мессенджеры голосом и дневник на настоящем Android (эмулятор CI):
 * OMNIX получает доступ к уведомлениям, тест публикует уведомление «из Telegram»
 * с кнопкой «Ответить», а дальше работают настоящие слушатель, хранилище,
 * движок решений (регулярные выражения Android, не JVM) и отправка через RemoteInput.
 */
@RunWith(AndroidJUnit4::class)
class MessengerAndJournalEmulatorTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val features: VoiceFeaturesEntryPoint
        get() = EntryPointAccessors.fromApplication(context.applicationContext, VoiceFeaturesEntryPoint::class.java)

    private val replies = mutableListOf<String>()
    private var replyLatch = CountDownLatch(1)
    private val replyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY_KEY)?.let {
                replies.add(it.toString())
                replyLatch.countDown()
            }
        }
    }

    private val listenerComponent: String
        get() = ComponentName(context, OmnixNotificationListener::class.java).flattenToString()

    @Before
    fun setUp() {
        MessengerApp.testPackages[context.packageName] = MessengerApp.TELEGRAM
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shell("pm grant ${context.packageName} ${Manifest.permission.POST_NOTIFICATIONS}")
        }
        shell("cmd notification allow_listener $listenerComponent")
        ContextCompat.registerReceiver(context, replyReceiver, IntentFilter(REPLY_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Test chats", NotificationManager.IMPORTANCE_DEFAULT))
        // Слушатель подключается асинхронно.
        assumeTrue("notification listener did not connect", waitFor(LISTENER_TIMEOUT_MS) { features.incomingMessageStore().listening })
    }

    @After
    fun tearDown() {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        runCatching { context.unregisterReceiver(replyReceiver) }
        shell("cmd notification disallow_listener $listenerComponent")
        MessengerApp.testPackages.remove(context.packageName)
        features.incomingMessageStore().clear()
    }

    @Test
    fun messageIsReadAndReplySentThroughNotification() = runBlocking {
        postChatMessage("Мама", "Ты где? Ужин готов")
        val store = features.incomingMessageStore()
        assertTrue("message not captured", waitFor(MESSAGE_TIMEOUT_MS) { store.unheard().any { it.sender == "Мама" } })

        // Голосовая фраза через настоящий движок решений: чтение без облака.
        val read = features.executionDecisionEngine().execute(
            ExecutionRequest(text = "прочитай сообщения", source = RequestSource.VOICE)
        )
        assertTrue("read=$read", read is ExecutionResult.Success)
        val spoken = (read as ExecutionResult.Success).text
        assertTrue(spoken, spoken.contains("Мама") && spoken.contains("Ужин готов"))
        assertTrue(store.unheard().isEmpty())

        // «Ответь маме …» — движок спрашивает подтверждение и называет чат.
        val reply = features.executionDecisionEngine().execute(
            ExecutionRequest(text = "ответь маме что скоро буду", source = RequestSource.VOICE)
        )
        if (reply is ExecutionResult.ConfirmationRequired) {
            assertTrue(reply.promptMessage, reply.promptMessage.contains("«Мама»") && reply.promptMessage.contains("Скоро буду"))
        }

        // Отправка через кнопку «Ответить» уведомления (то, что делает «да»).
        replyLatch = CountDownLatch(1)
        val sent = features.messengerReplyTool().execute(
            buildJsonObject {
                put("recipient", "маме")
                put("message", "Скоро буду")
            }
        )
        assertTrue("sent=$sent", sent.isSuccess)
        assertTrue("reply did not reach the chat", replyLatch.await(REPLY_TIMEOUT_MS, TimeUnit.MILLISECONDS))
        assertEquals("Скоро буду", replies.last())
    }

    @Test
    fun questionThatLooksLikeMessengerCommandIsNotRead() = runBlocking {
        postChatMessage("Ахмед", "Привет")
        val store = features.incomingMessageStore()
        assertTrue(waitFor(MESSAGE_TIMEOUT_MS) { store.unheard().isNotEmpty() })

        val tool = features.messengerReadTool()
        val bySender = tool.execute(buildJsonObject { put("sender", "ахмеда") })
        assertTrue(bySender.summary, bySender.summary.contains("Привет"))
        // Неизвестный отправитель — честное «нет», без чужих сообщений.
        val unknown = tool.execute(buildJsonObject { put("sender", "пушкин") })
        assertTrue(unknown.summary, !unknown.summary.contains("Привет"))
    }

    @Test
    fun journalEntryIsWrittenToFileAndReadBack() = runBlocking {
        val journal = features.journalStore()
        val before = journal.count()
        val engine = features.executionDecisionEngine()

        val added = engine.execute(ExecutionRequest(text = "запиши в дневник: проверка на эмуляторе", source = RequestSource.VOICE))
        assertTrue("added=$added", added is ExecutionResult.Success)
        assertEquals(before + 1, journal.count())

        val summary = engine.execute(ExecutionRequest(text = "итог дня", source = RequestSource.VOICE))
        assertTrue("summary=$summary", summary is ExecutionResult.Success)
        assertTrue((summary as ExecutionResult.Success).text.contains("проверка на эмуляторе"))

        assertEquals("проверка на эмуляторе", journal.removeLast()?.text)
    }

    private fun postChatMessage(sender: String, text: String) {
        val pending = PendingIntent.getBroadcast(
            context,
            0,
            Intent(REPLY_ACTION).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val action = NotificationCompat.Action.Builder(android.R.drawable.sym_action_chat, "Ответить", pending)
            .addRemoteInput(RemoteInput.Builder(REPLY_KEY).setLabel("Ответ").build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .build()
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName("Я").build())
            .addMessage(text, System.currentTimeMillis(), Person.Builder().setName(sender).setKey("chat-$sender").build())
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setStyle(style)
            .addAction(action)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
    }

    private fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).use { fd ->
            java.io.FileInputStream(fd.fileDescriptor).use { it.readBytes() }
        }
    }

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(POLL_MS)
        }
        return condition()
    }

    private companion object {
        const val CHANNEL = "omnix_test_chats"
        const val NOTIFICATION_ID = 4242
        const val REPLY_ACTION = "com.omnix.assistant.test.REPLY"
        const val REPLY_KEY = "reply_text"
        const val LISTENER_TIMEOUT_MS = 15_000L
        const val MESSAGE_TIMEOUT_MS = 10_000L
        const val REPLY_TIMEOUT_MS = 5_000L
        const val POLL_MS = 200L
    }
}
