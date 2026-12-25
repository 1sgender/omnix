package com.omnix.assistant.agent.tools.accessibility

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * OmnixAccessibilityService
 *
 * Позволяет OMNIX взаимодействовать с экранными элементами, делать системные скриншоты,
 * автономно переключать плитки быстрых настроек (Quick Settings), считывать UI-контекст и нажимать кнопки без касания экрана.
 *
 * ## Privacy boundary (P1-2)
 *
 * Accessibility без границы читает ЛЮБОЙ экран — включая банки, пароли и 2FA.
 * Все операции (чтение/ввод/клики/скролл) проходят через
 * [AccessibilityPrivacyPolicy]:
 *
 * ```text
 * Allowed apps      → доступны
 * Sensitive apps    → никогда не читаются / не управляются (явный allow перекрывает)
 * Lock screen / GMS → никогда не доступны (не перекрывается)
 * Password fields   → никогда не читаются и не заполняются
 * ```
 *
 * Audit-лог фиксирует ТОЛЬКО пакет + действие + решение — без содержимого
 * экрана и без вводимого текста (длины допустимы).
 */
class OmnixAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "OmnixAccessibility"
        private const val MAX_SCREEN_TEXT_CHARS = 20_000
        private const val MAX_SCREEN_NODES = 2_000
        private const val LOOK_AGAIN_MS = 250L

        var instance: OmnixAccessibilityService? = null
            private set

        fun isServiceRunning(): Boolean = instance != null

        /** Растёт с каждым изменением экрана: по нему ждут, пока чужое приложение откроется или дорисуется. */
        private val screenVersion = MutableStateFlow(0L)

        fun currentScreenVersion(): Long = screenVersion.value

        /** @return true — экран изменился после версии [since], false — за [maxMs] ничего не произошло. */
        suspend fun awaitScreenChange(since: Long, maxMs: Long): Boolean =
            withTimeoutOrNull(maxMs) { screenVersion.first { it != since } } != null

        /**
         * Ждёт, пока [ready] не вернёт ответ: проверяет сразу и после каждого изменения экрана.
         * @return null — за [maxMs] не дождались.
         */
        suspend fun <T : Any> awaitOnScreen(maxMs: Long, ready: () -> T?): T? = withTimeoutOrNull(maxMs) {
            var answer: T? = null
            while (answer == null) {
                val seen = screenVersion.value
                answer = ready()
                // Событие могло не прийти (окно без спецвозможностей) — на этот случай смотрим и сами.
                if (answer == null) awaitScreenChange(seen, LOOK_AGAIN_MS)
            }
            answer
        }

        /** Пакет приложения на экране; null — экран погашен или служба выключена. */
        fun activePackage(): String? = runCatching { instance?.appRoot()?.packageName?.toString() }.getOrNull()

        fun performGlobalAction(action: Int): Boolean {
            return instance?.performGlobalAction(action) ?: false
        }

        fun takeSystemScreenshot(): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                instance?.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) ?: false
            } else {
                false
            }
        }

        // =====================================================================
        // Privacy policy (P1-2)
        // =====================================================================

        /**
         * Privacy-конфигурация читается из того же SharedPreferences-файла,
         * который пишет [AccessibilityPrivacyStore] (синхронное чтение:
         * AccessibilityService не участвует в Hilt-графе и не может
         * подписываться на DataStore-потоки).
         */
        private fun privacyPolicy(service: OmnixAccessibilityService): AccessibilityPrivacyPolicy {
            val ownPackage = service.packageName ?: ""
            val store = AccessibilityPrivacyStore(service.applicationContext ?: service)
            return AccessibilityPrivacyPolicy(
                configProvider = { store.current(ownPackage) },
                ownPackage = ownPackage
            )
        }

        /**
         * Решение политики для пакета, владеющего активным окном.
         * Пакет определяем по самому окну (а не по событию onAccessibilityEvent —
         * события приходят от всех окон, включая системные оверлеи).
         */
        fun activeWindow(): Pair<PolicyDecision, AccessibilityNodeInfo?> {
            val service = instance ?: return PolicyDecision.Blocked(
                BlockedReason.SYSTEM_UI_LOCK_SCREEN, null
            ) to null
            val root = service.appRoot() ?: run {
                return PolicyDecision.Blocked(BlockedReason.SYSTEM_UI_LOCK_SCREEN, null) to null
            }
            val pkg = try {
                root.packageName?.toString()
            } catch (_: Exception) {
                null
            }
            return privacyPolicy(service).decidePackage(pkg) to root
        }

        private fun auditLog(action: String, decision: PolicyDecision) {
            when (decision) {
                is PolicyDecision.Blocked ->
                    // В лог идёт только имя пакета и причина; НЕ содержимое экрана.
                    Log.i(TAG, "privacy block action=$action reason=${decision.reason} pkg=${decision.packageName}")
                is PolicyDecision.Allowed ->
                    Log.d(TAG, "privacy allow action=$action")
            }
        }

        /**
         * Считывает текстовый контент экрана с учётом privacy-границы.
         * Парольные поля (isPassword) пропускаются на любом уровне дерева —
         * независимо от доверия к приложению.
         */
        fun getScreenContent(): AccessibilityReadResult {
            val (decision, rootNode) = activeWindow()
            if (decision is PolicyDecision.Blocked) {
                auditLog("read_screen", decision)
                return AccessibilityReadResult.PrivacyBlocked(decision)
            }
            rootNode ?: return AccessibilityReadResult.Unavailable

            val sb = StringBuilder()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(rootNode)
            var visited = 0
            var passwordFieldsSkipped = 0
            var sanitizedValues = 0

            while (queue.isNotEmpty() && visited < MAX_SCREEN_NODES && sb.length < MAX_SCREEN_TEXT_CHARS) {
                val node = queue.removeFirst()
                visited++

                // Парольные поля не читаем и их текст не трогаем;
                // детей обходим — соседние элементы могут быть не чувствительны.
                val isPassword = try {
                    node.isPassword
                } catch (_: Exception) {
                    true // fail-closed: не смогли прочитать флаг — считаем паролем
                }
                if (isPassword) {
                    passwordFieldsSkipped++
                } else {
                    val value = node.text?.toString()?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    if (value != null) {
                        // Слой 3 (контентный): OTP-коды/картоподобные номера,
                        // всплывшие в обычном приложении, маскируются ДО выхода
                        // из capture — в LLM они не попадают в любом виде.
                        val (safeValue, maskedCount) = ScreenTextSanitizer.sanitize(value)
                        sanitizedValues += maskedCount
                        val remaining = MAX_SCREEN_TEXT_CHARS - sb.length
                        sb.append(safeValue.take(remaining)).append(". ")
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let(queue::addLast)
                }
            }

            val fullText = sb.toString().take(MAX_SCREEN_TEXT_CHARS).trim()
            return if (fullText.isNotBlank()) {
                AccessibilityReadResult.Content(
                    text = fullText,
                    passwordFieldsSkipped = passwordFieldsSkipped,
                    sanitizedValues = sanitizedValues
                )
            } else {
                AccessibilityReadResult.Empty(passwordFieldsSkipped, sanitizedValues)
            }
        }

        /**
         * Вводит текст в сфокусированное редактируемое поле (ACTION_SET_TEXT).
         *
         * Парольные поля НЕ заполняются никогда: пароль, продиктованный голосом,
         * остался бы в истории распознавания и логах STT. Возвращаем честный
         * «нужно действие пользователя».
         */
        fun typeText(text: String): AccessibilityActionResult {
            if (text.isEmpty()) return AccessibilityActionResult.Failed

            val (decision, rootNode) = activeWindow()
            if (decision is PolicyDecision.Blocked) {
                auditLog("type_text", decision)
                return AccessibilityActionResult.PrivacyBlocked(decision)
            }
            rootNode ?: return AccessibilityActionResult.Unavailable

            val editable = findEditableNode(rootNode)
                ?: run {
                    Log.w(TAG, "typeText: no editable field found on screen")
                    return AccessibilityActionResult.NotFound
                }

            val targetIsPassword = try {
                editable.isPassword
            } catch (_: Exception) {
                true // fail-closed
            }
            if (targetIsPassword) {
                auditLog("type_text", PolicyDecision.Blocked(BlockedReason.SENSITIVE_CATEGORY, null))
                return AccessibilityActionResult.PasswordFieldBlocked
            }

            val setTextArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val success = editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArgs)
            // Не пишем введённый текст в logcat: поле может содержать пароль,
            // токен или персональные данные.
            Log.d(TAG, "typeText into editable field result: $success, chars=${text.length}")
            return if (success) AccessibilityActionResult.Performed else AccessibilityActionResult.Failed
        }

        private fun findEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null

            // Сначала сфокусированное поле ввода.
            val focused = node.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused?.isEditable == true) return focused

            if (node.isEditable) return node

            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                val found = findEditableNode(child)
                if (found != null) return found
            }
            return null
        }

        /**
         * Нажимает кнопку, у которой подпись (contentDescription) совпадает с одной из
         * [descriptions] целиком, и только в окне одного из [packages]. Точное совпадение,
         * а не «содержит»: кнопка «Отправить» в мессенджере не должна спутаться с
         * пунктом «Отправить контакт».
         */
        fun clickExactDescription(
            packages: Set<String>,
            descriptions: Set<String>,
            /** Нажимаем, только если этот текст стоит в поле ввода: иначе уйдёт чужой черновик. */
            typed: String
        ): AccessibilityActionResult {
            val (decision, rootNode) = activeWindow()
            if (decision is PolicyDecision.Blocked) {
                auditLog("send_click", decision)
                return AccessibilityActionResult.PrivacyBlocked(decision)
            }
            rootNode ?: return AccessibilityActionResult.Unavailable
            val pkg = runCatching { rootNode.packageName?.toString() }.getOrNull()
            if (pkg == null || pkg !in packages) return AccessibilityActionResult.NotFound
            val wanted = descriptions.map { it.lowercase() }.toSet()
            val draft = typed.withoutSpaces()
            var button: AccessibilityNodeInfo? = null
            var draftSeen = false
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(rootNode) }
            var visited = 0
            while (queue.isNotEmpty() && visited < MAX_SCREEN_NODES && (button == null || !draftSeen)) {
                val node = queue.removeFirst()
                visited++
                if (node.isVisibleToUser) {
                    val desc = node.contentDescription?.toString()?.lowercase()?.trim()
                    if (button == null && desc != null && desc in wanted) button = node
                    if (node.isEditable && node.text?.toString()?.withoutSpaces() == draft) draftSeen = true
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
            }
            if (button == null || !draftSeen) return AccessibilityActionResult.NotFound
            val clicked = button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            Log.d(TAG, "clickExactDescription result=$clicked")
            return if (clicked) AccessibilityActionResult.Performed else AccessibilityActionResult.Failed
        }

        private fun String.withoutSpaces(): String = filterNot(Char::isWhitespace)
    }

    /** Окно приложения под капсулой OMNIX: сама капсула — не то, на что смотрит человек. */
    private fun appRoot(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow
        if (root != null && root.packageName?.toString() != packageName) return root
        val app = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        return (app.firstOrNull { it.isFocused } ?: app.firstOrNull { it.isActive } ?: app.firstOrNull())?.root ?: root
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.d(TAG, "OmnixAccessibilityService connected and active")
    }

    /** Содержимое события не читаем: важно только то, что экран изменился. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        screenVersion.update { it + 1 }
    }

    override fun onInterrupt() {
        Log.d(TAG, "OmnixAccessibilityService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "OmnixAccessibilityService destroyed")
        instance = null
    }
}

/** Результат чтения экрана с учётом privacy-границы. */
sealed interface AccessibilityReadResult {
    /** Экран прочитан. */
    data class Content(
        val text: String,
        val passwordFieldsSkipped: Int,
        /** Значений, замаскированных контентным санитайзером (OTP/карты). */
        val sanitizedValues: Int = 0
    ) : AccessibilityReadResult

    /** Экран пуст (или только парольные поля, которые мы не читаем). */
    data class Empty(
        val passwordFieldsSkipped: Int,
        /** Значений, замаскированных контентным санитайзером. */
        val sanitizedValues: Int = 0
    ) : AccessibilityReadResult

    /** Чтение запрещено privacy-политикой. Контент НЕ извлекается. */
    data class PrivacyBlocked(val decision: PolicyDecision.Blocked) : AccessibilityReadResult

    /** Активного окна нет (экран заблокирован / сервис без окна). */
    object Unavailable : AccessibilityReadResult
}

/** Результат действия (клик/ввод/скролл) с учётом privacy-границы. */
sealed interface AccessibilityActionResult {
    /** Действие выполнено. */
    object Performed : AccessibilityActionResult

    /** Целевой элемент не найден. */
    object NotFound : AccessibilityActionResult

    /** Действие не выполнено (системная ошибка performAction). */
    object Failed : AccessibilityActionResult

    /** Активного окна нет. */
    object Unavailable : AccessibilityActionResult

    /** Действие запрещено privacy-политикой. НЕ выполняется. */
    data class PrivacyBlocked(val decision: PolicyDecision.Blocked) : AccessibilityActionResult

    /** Целевое поле — парольное: голосовой ввод туда запрещён по дизайну. */
    object PasswordFieldBlocked : AccessibilityActionResult
}
