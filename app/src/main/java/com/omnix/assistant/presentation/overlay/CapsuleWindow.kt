package com.omnix.assistant.presentation.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.omnix.assistant.agent.tools.accessibility.OmnixAccessibilityService
import com.omnix.assistant.core.permission.OmnixOverlay

/**
 * Окно капсулы. Не берёт фокус: клавиатура и само приложение под ней работают как обычно.
 * Показать можно через специальные возможности или с разрешением «Поверх других приложений».
 * Вызывать только в главном потоке.
 */
internal class CapsuleWindow(
    private val context: Context,
    private val onUserTouch: () -> Unit,
    private val content: @Composable () -> Unit
) {
    private var shown: Pair<WindowManager, Root>? = null

    val isShown: Boolean get() = shown?.second?.isAttachedToWindow == true

    fun show(): Boolean {
        if (isShown) return true
        hide()
        val service = OmnixAccessibilityService.instance
        val type = when {
            service != null -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Settings.canDrawOverlays(context) -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> return false
        }
        val manager = (service ?: context).getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val root = Root(context, type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, onUserTouch, content)
        return try {
            manager.addView(root, layout(type, manager))
            root.start()
            shown = manager to root
            true
        } catch (e: RuntimeException) {
            // Службу или разрешение выключили в эту же секунду (BadTokenException, SecurityException).
            Log.w(TAG, "capsule not shown: ${e.javaClass.simpleName}")
            false
        }
    }

    fun hide() {
        val (manager, root) = shown ?: return
        shown = null
        root.stop()
        // Окно мог убрать сам Android вместе со службой.
        runCatching { manager.removeViewImmediate(root) }
    }

    private fun layout(type: Int, manager: WindowManager): WindowManager.LayoutParams {
        val metrics = context.resources.displayMetrics
        fun px(dp: Int) = (dp * metrics.density).toInt()
        return WindowManager.LayoutParams(
            minOf(metrics.widthPixels - px(SIDE_DP * 2), px(MAX_WIDTH_DP)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = px(TOP_DP)
            title = "OMNIX"
            windowAnimations = android.R.style.Animation_Toast
            // Окно специальных возможностей Android ставит от самого верха экрана: часы и вырез камеры обходим сами.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                y += manager.currentWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
            }
        }
    }

    /** Compose вне Activity: жизненный цикл и сохранённое состояние окно держит само. */
    @SuppressLint("ViewConstructor")
    private class Root(
        context: Context,
        private val allowsLaunch: Boolean,
        private val onUserTouch: () -> Unit,
        content: @Composable () -> Unit
    ) : FrameLayout(context), LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val savedState = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

        init {
            savedState.performRestore(null)
            registry.currentState = Lifecycle.State.CREATED
            setViewTreeLifecycleOwner(this)
            setViewTreeSavedStateRegistryOwner(this)
            addView(
                ComposeView(context).apply {
                    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    setContent(content)
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
        }

        fun start() {
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun stop() {
            registry.currentState = Lifecycle.State.DESTROYED
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            OmnixOverlay.allowsLaunch = allowsLaunch && visibility == View.VISIBLE
            if (visibility != View.VISIBLE) OmnixOverlay.bounds = null
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            val (x, y) = IntArray(2).also(::getLocationOnScreen)
            OmnixOverlay.bounds = Rect(x, y, x + width, y + height)
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                // Так же Android сообщает и о нажатиях самой службы. За пальцем стоит сенсор, за ними — ничего.
                if (event.deviceId > 0) onUserTouch()
                return true
            }
            return super.dispatchTouchEvent(event)
        }
    }

    private companion object {
        const val TAG = "OmnixCapsule"
        const val SIDE_DP = 12
        const val MAX_WIDTH_DP = 380

        /** Отступ от строки состояния. */
        const val TOP_DP = 8
    }
}
