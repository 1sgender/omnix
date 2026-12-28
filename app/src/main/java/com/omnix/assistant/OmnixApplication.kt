package com.omnix.assistant

import android.app.Application
import android.content.Context
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenProgress
import com.omnix.assistant.core.crash.CrashCapture
import com.omnix.assistant.core.locale.OwnAppLocale
import com.omnix.assistant.core.network.road.Road
import com.omnix.assistant.core.network.road.SharedRoad
import com.omnix.assistant.core.permission.AppVisibility
import com.omnix.assistant.presentation.overlay.CapsuleOverlay
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class OmnixApplication : Application() {
    @Inject
    lateinit var screenProgress: ScreenProgress

    @Inject
    lateinit var capsule: Lazy<CapsuleOverlay>

    @Inject
    lateinit var road: Lazy<Road>

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(OwnAppLocale.wrap(newBase))
    }

    override fun onCreate() {
        // Java-краши пишутся в files/crash/ ДО любой другой логики —
        // приложение sideload-ится, Play Console нет, других источников
        // стека нет. Системный диалог «приложение закрыто» сохраняется.
        CrashCapture.install(this)
        super.onCreate()
        AppVisibility.attach(this)
        showCapsuleForScreenWork()
        findRoadToServer()
        // H-06: автоматический reconcile на холодный старт убран.
        //
        // Раньше здесь дёргался AutomationScheduleReceiver напрямую — это
        // было дорого и провоцировало двойную работу на screen-on/password-prompt.
        // Теперь reconcile запускается:
        //
        //   1. По BOOT_COMPLETED → WorkManager unique work "automation-reconcile"
        //      (KEEP policy, 5s initial delay, переживёт doze/process-death);
        //   2. При MY_PACKAGE_REPLACED / TIME_CHANGED / TIMEZONE_CHANGED напрямую
        //      в AutomationScheduleReceiver;
        //   3. По расписанию (ACTION_TRIGGER от AlarmManager).
    }

    /** Путь к серверу ищется сразу при запуске, чтобы первый вопрос его не ждал. */
    private fun findRoadToServer() {
        SharedRoad.find = road::get
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { road.get().start() }
    }

    /** Просьбу из чата OMNIX выполняет и при выключенной службе голоса: капсула с «Стоп» нужна и тогда. */
    private fun showCapsuleForScreenWork() {
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            screenProgress.step.first { it != null }
            capsule.get().start()
        }
    }
}
