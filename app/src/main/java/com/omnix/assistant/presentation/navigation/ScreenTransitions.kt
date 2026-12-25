package com.omnix.assistant.presentation.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.unit.IntOffset
import com.omnix.assistant.presentation.design.OmnixMotionTokens

/**
 * Куда человек идёт. Направление движения совпадает с направлением в приложении: вглубь — экран
 * приезжает справа, назад — уезжает вправо, соседняя вкладка — короткий сдвиг в её сторону,
 * переводчик (отдельный режим без вкладок) поднимается снизу.
 */
internal enum class ScreenMove { PUSH, POP, COVER, UNCOVER, TAB_NEXT, TAB_PREVIOUS }

/** [pop] — уходим «Назад»; нажатие на вкладку — не «Назад», даже если экран под ней уже был открыт. */
internal fun screenMove(from: String?, to: String?, pop: Boolean): ScreenMove {
    val translator = OmnixDestination.Translator.route
    val tabs = OmnixDestination.primary.map { it.route }
    return when {
        to == translator && !pop -> ScreenMove.COVER
        from == translator && pop -> ScreenMove.UNCOVER
        to in tabs && (!pop || from in tabs) ->
            if (tabs.indexOf(to) > tabs.indexOf(tabForRoute(from)?.route)) ScreenMove.TAB_NEXT else ScreenMove.TAB_PREVIOUS
        pop -> ScreenMove.POP
        else -> ScreenMove.PUSH
    }
}

/** Как появляется новый экран. */
internal fun ScreenMove.enter(motion: OmnixMotionTokens): EnterTransition {
    // «Убрать анимацию»: экраны только проступают, ничего не ездит (§29).
    if (motion.smooth.still) return fadeIn(tween(motion.screenEnterMs))
    val slide = motion.smooth.spec(IntOffset.VisibilityThreshold)
    val follow = motion.smooth.spec<Float>()
    return when (this) {
        ScreenMove.PUSH -> slideInHorizontally(slide) { it }
        ScreenMove.POP -> slideInHorizontally(slide) { -(it * PARALLAX).toInt() } + fadeIn(follow, DIMMED)
        ScreenMove.COVER -> slideInVertically(slide) { it }
        ScreenMove.UNCOVER -> scaleIn(follow, RECEDED) + fadeIn(follow, DIMMED)
        ScreenMove.TAB_NEXT -> fadeIn(tween(motion.contentFadeMs)) + slideInHorizontally(slide) { it / TAB_SHIFT }
        ScreenMove.TAB_PREVIOUS -> fadeIn(tween(motion.contentFadeMs)) + slideInHorizontally(slide) { -it / TAB_SHIFT }
    }
}

/** Как уходит прежний экран. */
internal fun ScreenMove.exit(motion: OmnixMotionTokens): ExitTransition {
    if (motion.smooth.still) return fadeOut(tween(motion.screenExitMs))
    val slide = motion.smooth.spec(IntOffset.VisibilityThreshold)
    val follow = motion.smooth.spec<Float>()
    return when (this) {
        ScreenMove.PUSH -> slideOutHorizontally(slide) { -(it * PARALLAX).toInt() } + fadeOut(follow, DIMMED)
        ScreenMove.POP -> slideOutHorizontally(slide) { it }
        ScreenMove.COVER -> scaleOut(follow, RECEDED) + fadeOut(follow, DIMMED)
        ScreenMove.UNCOVER -> slideOutVertically(slide) { it }
        ScreenMove.TAB_NEXT -> fadeOut(tween(motion.contentFadeMs)) + slideOutHorizontally(slide) { -it / TAB_SHIFT }
        ScreenMove.TAB_PREVIOUS -> fadeOut(tween(motion.contentFadeMs)) + slideOutHorizontally(slide) { it / TAB_SHIFT }
    }
}

/** Нижний экран едет медленнее верхнего и темнеет: видно, что он остался под ним. */
private const val PARALLAX = 0.28f
private const val DIMMED = 0.45f
private const val RECEDED = 0.93f
private const val TAB_SHIFT = 12
