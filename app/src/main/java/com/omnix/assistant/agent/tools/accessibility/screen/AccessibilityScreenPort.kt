package com.omnix.assistant.agent.tools.accessibility.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.omnix.assistant.agent.tools.accessibility.OmnixAccessibilityService
import com.omnix.assistant.agent.tools.accessibility.PolicyDecision
import com.omnix.assistant.agent.tools.device.OpenAppTool
import com.omnix.assistant.core.permission.OmnixOverlay
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import kotlin.coroutines.resume

/**
 * Экран телефона через службу специальных возможностей. Границы те же, что у остальных действий:
 * банки, пароли и экран блокировки политика не отдаёт. Снимок экрана живёт только в памяти до
 * следующего взгляда — ни в журнал, ни в облако он не попадает.
 */
class AccessibilityScreenPort @Inject constructor(
    private val openApp: OpenAppTool,
    private val progress: ScreenProgress
) : ScreenPort {

    private var nodes: List<AccessibilityNodeInfo> = emptyList()
    private var seenVersion = 0L

    override fun look(): ScreenView {
        seenVersion = OmnixAccessibilityService.currentScreenVersion()
        val (decision, root) = OmnixAccessibilityService.activeWindow()
        nodes = emptyList()
        root ?: return ScreenView.Gone
        if (decision is PolicyDecision.Blocked) return ScreenView.Blocked(decision)

        val found = ArrayList<AccessibilityNodeInfo>()
        val elements = ArrayList<ScreenElement>()
        val queue = ArrayDeque<Visit>().apply { add(Visit(root, insideClickable = false, list = NO_LIST)) }
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val (node, insideClickable, list) = queue.removeFirst()
            val number = visited++
            if (!node.isVisibleToUser) continue
            if (node.isUseful()) {
                elements += node.toElement(found.size, insideClickable, list)
                found += node
            }
            val inner = Visit(
                node = node,
                insideClickable = insideClickable || node.isClickable,
                list = if (node.isScrollable || node.collectionInfo != null) number else list
            )
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue += inner.copy(node = it) }
        }
        nodes = found
        return ScreenView.Ready(elements)
    }

    override suspend fun tap(element: ScreenElement): Boolean {
        val node = nodes.getOrNull(element.index) ?: return false
        if (element.editable) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val target = generateSequence(node) { it.parent }.take(MAX_PARENTS).firstOrNull { it.isClickable }
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        // Кнопка нарисована самим приложением и действий не объявляет — нажимаем пальцем в её середину.
        return touch(element.box)
    }

    override fun type(element: ScreenElement, text: String): Boolean {
        val node = nodes.getOrNull(element.index) ?: return false
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    override fun submit(element: ScreenElement): Boolean {
        val node = nodes.getOrNull(element.index) ?: return false
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && node.performAction(AccessibilityAction.ACTION_IME_ENTER.id)
    }

    override fun scroll(down: Boolean): Boolean {
        val (decision, root) = OmnixAccessibilityService.activeWindow()
        if (root == null || decision is PolicyDecision.Blocked) return false
        val list = largestList(root) ?: return false
        return list.performAction(
            if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )
    }

    override fun press(step: ScreenStep): Boolean = when (step) {
        ScreenStep.Back -> OmnixAccessibilityService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        ScreenStep.Home -> OmnixAccessibilityService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        ScreenStep.Recents -> OmnixAccessibilityService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
        else -> false
    }

    override suspend fun open(step: ScreenStep.Open): Opening {
        val result = openApp.execute(
            buildJsonObject {
                put("app_name", step.app)
                step.search?.let { put("search", it) }
            }
        )
        if (!result.isSuccess) return Opening.Failed(result.summary)
        fun data(name: String) = result.data?.get(name) as? JsonPrimitive
        val opened = Opening.Opened(searched = data("searched")?.booleanOrNull == true)
        // Следующий шаг не должен нажать на то, что было на экране до запуска.
        val wanted = data("package")?.contentOrNull ?: return opened
        OmnixAccessibilityService.awaitOnScreen(APP_START_MS) { wanted.takeIf { it == OmnixAccessibilityService.activePackage() } }
            ?: return Opening.Failed("«${step.app}» не открылось.")
        return opened
    }

    override suspend fun awaitChange(maxMs: Long) {
        // Событие приходит до того, как приложение дорисовало экран.
        if (OmnixAccessibilityService.awaitScreenChange(seenVersion, maxMs)) delay(DRAW_MS)
    }

    private suspend fun touch(box: ScreenBox): Boolean {
        val service = OmnixAccessibilityService.instance ?: return false
        if (box.width <= 0 || box.height <= 0) return false
        val x = (box.left + box.right) / 2f
        val y = (box.top + box.bottom) / 2f
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, TOUCH_MS))
            .build()
        return OmnixOverlay.outOfTheWay(x, y) {
            progress.touching {
                suspendCancellableCoroutine { result ->
                    val callback = object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(description: GestureDescription?) = result.resume(true)
                        override fun onCancelled(description: GestureDescription?) = result.resume(false)
                    }
                    if (!service.dispatchGesture(gesture, callback, null)) result.resume(false)
                }
            }
        }
    }

    private data class Visit(val node: AccessibilityNodeInfo, val insideClickable: Boolean, val list: Int)

    private companion object {
        const val NO_LIST = -1
        const val MAX_NODES = 2_000
        const val MAX_PARENTS = 12
        const val TOUCH_MS = 40L
        const val DRAW_MS = 30L
        const val APP_START_MS = 10_000L

        fun AccessibilityNodeInfo.isUseful(): Boolean =
            isClickable || isEditable || !text.isNullOrBlank() || !contentDescription.isNullOrBlank()

        fun AccessibilityNodeInfo.box(): ScreenBox {
            val bounds = Rect().also(::getBoundsInScreen)
            return ScreenBox(bounds.left, bounds.top, bounds.right, bounds.bottom)
        }

        fun AccessibilityNodeInfo.toElement(index: Int, insideClickable: Boolean, list: Int): ScreenElement {
            // Содержимое пароля не читаем даже для поиска кнопки.
            val hint = hintText?.toString().orEmpty()
            val shown = if (isPassword) "" else text?.toString()?.trim().orEmpty()
            return ScreenElement(
                index = index,
                text = if (isShowingHintText) "" else shown,
                description = contentDescription?.toString()?.trim().orEmpty(),
                hint = if (isShowingHintText) shown.ifEmpty { hint } else hint,
                id = viewIdResourceName?.substringAfterLast('/').orEmpty(),
                clickable = isClickable,
                insideClickable = insideClickable,
                editable = isEditable,
                focused = isFocused,
                password = isPassword,
                list = list,
                box = box()
            )
        }

        fun largestList(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            var best: AccessibilityNodeInfo? = null
            var bestArea = 0L
            var visited = 0
            while (queue.isNotEmpty() && visited++ < MAX_NODES) {
                val node = queue.removeFirst()
                if (!node.isVisibleToUser) continue
                val area = if (node.isScrollable) node.box().area else 0
                if (area > bestArea) {
                    best = node
                    bestArea = area
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
            }
            return best
        }
    }
}
