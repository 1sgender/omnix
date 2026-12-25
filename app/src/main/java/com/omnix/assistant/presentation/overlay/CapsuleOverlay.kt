package com.omnix.assistant.presentation.overlay

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenProgress
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenRunStep
import com.omnix.assistant.core.locale.OwnAppLocale
import com.omnix.assistant.core.permission.AppVisibility
import com.omnix.assistant.core.permission.OmnixOverlay
import com.omnix.assistant.data.preferences.SettingsDataStore
import com.omnix.assistant.presentation.design.OmnixAppearance
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.voice.orchestrator.OrchestratorMode
import com.omnix.assistant.voice.orchestrator.VoiceInteractionOrchestrator
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * OMNIX поверх всех приложений: пока он слушает, думает, отвечает или нажимает за человека, сверху
 * видна капсула. Приложение не закрывается и не сворачивается — говорить можно, глядя в него.
 */
@Singleton
class CapsuleOverlay @Inject constructor(
    @ApplicationContext private val context: Context,
    private val orchestrator: VoiceInteractionOrchestrator,
    private val progress: ScreenProgress,
    private val settings: SettingsDataStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val started = AtomicBoolean(false)
    private val locked = MutableStateFlow(false)
    private var shown by mutableStateOf<CapsuleState?>(null)

    private val window = CapsuleWindow(OwnAppLocale.wrap(context), progress::onUserTouch) {
        val level by orchestrator.audioLevel.collectAsStateWithLifecycle()
        OmnixTheme(appearance = OmnixAppearance.Dark) {
            shown?.let { state ->
                Capsule(
                    state = state,
                    level = level,
                    onStop = ::stop,
                    onConfirm = orchestrator::confirmPendingToolCallFromUi,
                    onCancel = orchestrator::cancelPendingToolCallFromUi
                )
            }
        }
    }

    /** Повторный вызов ничего не делает: зовут и служба голоса, и первое действие на экране. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        watchLock()
        scope.launch {
            combine(voice(), place()) { voice, place ->
                voice.copy(run = place.run, omnixOnScreen = place.omnixOnScreen, locked = place.locked)
                    .takeIf { place.allowed }?.let(::capsuleOf)
            }.distinctUntilChanged().collectLatest(::render)
        }
    }

    /** Что сейчас на экране телефона, кроме самой капсулы. */
    private data class Place(val run: ScreenRunStep?, val omnixOnScreen: Boolean, val locked: Boolean, val allowed: Boolean)

    private fun voice() = combine(
        orchestrator.currentMode, orchestrator.assistantState, orchestrator.spokenSentence, orchestrator.confirmationPrompt
    ) { mode, state, spoken, question -> CapsuleInput(mode, state, spoken, question) }

    private fun place() = combine(
        progress.step, AppVisibility.foreground, locked, settings.capsuleEnabledFlow, OmnixOverlay.hidden
    ) { run, foreground, locked, enabled, hidden -> Place(run, foreground, locked, enabled && !hidden) }

    private suspend fun render(state: CapsuleState?) {
        if (state == null) {
            // Между «слушаю», «думаю» и «отвечаю» бывает миг без состояния: капсула не должна мигать.
            if (!OmnixOverlay.hidden.value) delay(LINGER_MS)
            window.hide()
            shown = null
        } else {
            shown = state
            window.show()
        }
    }

    private fun stop() {
        when {
            progress.step.value != null -> progress.stop()
            // В ожидании то же нажатие включило бы микрофон.
            orchestrator.currentMode.value != OrchestratorMode.STANDBY_WAKE_WORD -> orchestrator.toggleListeningFromUi()
        }
    }

    private fun watchLock() {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        locked.value = keyguard.isKeyguardLocked
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                locked.value = intent.action == Intent.ACTION_SCREEN_OFF || keyguard.isKeyguardLocked
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private companion object {
        const val LINGER_MS = 350L
    }
}
