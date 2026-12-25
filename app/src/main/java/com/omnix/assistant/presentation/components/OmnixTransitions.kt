package com.omnix.assistant.presentation.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.omnix.assistant.presentation.design.OmnixMotionTokens
import com.omnix.assistant.presentation.design.OmnixTheme

/*
 * Одинаковые движения для всего приложения. Каждое отвечает на вопрос «что изменилось»: блок
 * раздвинул соседей, кнопка появилась под пальцем, один значок стал другим (§28). При «Убрать
 * анимацию» в настройках телефона пружины не двигают ничего, остаётся короткое проявление (§29).
 */

/** Блок появляется между другими: место раздвигается пружиной, содержимое проступает. */
fun OmnixMotionTokens.reveal(): EnterTransition =
    fadeIn(tween(contentFadeMs)) + expandVertically(smooth.spec(IntSize.VisibilityThreshold))

fun OmnixMotionTokens.conceal(): ExitTransition =
    fadeOut(tween(contentFadeMs)) + shrinkVertically(smooth.spec(IntSize.VisibilityThreshold))

/** Небольшая круглая кнопка или отметка вырастает из точки. */
fun OmnixMotionTokens.pop(): EnterTransition = fadeIn(tween(contentFadeMs)) + scaleIn(bouncy.spec(), POP_SCALE)

fun OmnixMotionTokens.unpop(): ExitTransition = fadeOut(tween(contentFadeMs)) + scaleOut(snappy.spec(), POP_SCALE)

/** Показывает [value], пока он есть; когда его убрали, доигрывает уход с последним значением. */
@Composable
fun <T : Any> OmnixPresence(value: T?, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    val last = remember { Last<T>() }
    if (value != null) last.value = value
    val motion = OmnixTheme.motion
    AnimatedVisibility(visible = value != null, modifier = modifier, enter = motion.reveal(), exit = motion.conceal()) {
        (value ?: last.value)?.let { content(it) }
    }
}

private class Last<T : Any>(var value: T? = null)

/**
 * Полоса, которая появляется, меняет содержимое и убирается на месте: высота едет пружиной, соседи
 * не дёргаются. Пока [key] тот же, содержимое обновляется без проявления.
 */
@Composable
fun <T> OmnixMorph(state: T, modifier: Modifier = Modifier, key: (T) -> Any? = { it }, content: @Composable (T) -> Unit) {
    val motion = OmnixTheme.motion
    AnimatedContent(
        targetState = state,
        modifier = modifier,
        transitionSpec = {
            fadeIn(tween(motion.contentFadeMs)) togetherWith fadeOut(tween(motion.contentFadeMs)) using
                SizeTransform { _, _ -> motion.smooth.spec(IntSize.VisibilityThreshold) }
        },
        contentKey = key,
        label = "omnixMorph"
    ) { shown -> Box(Modifier.fillMaxWidth()) { content(shown) } }
}

/** Список, из которого убирают и в который добавляют строки: карточка меняет высоту плавно. */
fun Modifier.omnixListSize(): Modifier = composed {
    animateContentSize(OmnixTheme.motion.smooth.spec(IntSize.VisibilityThreshold))
}

/** Пока [active], кнопка медленно дышит: телефон слушает. Кадры рисует слой, экран не пересобирается. */
fun Modifier.omnixBreathe(active: Boolean): Modifier = composed {
    if (!active || OmnixTheme.reducedMotion) return@composed Modifier
    val breath = rememberInfiniteTransition(label = "omnixBreathe").animateFloat(
        initialValue = 1f,
        targetValue = BREATHE_SCALE,
        animationSpec = infiniteRepeatable(tween((OmnixTheme.motion.thinkingPulseMs / 2).coerceAtLeast(1)), RepeatMode.Reverse),
        label = "omnixBreatheScale"
    )
    graphicsLayer {
        scaleX = breath.value
        scaleY = breath.value
    }
}

/** Кнопка, которая сейчас не нажимается, гаснет на месте, а не исчезает: соседние не сдвигаются под пальцем. */
fun Modifier.omnixDimmed(dimmed: Boolean): Modifier = composed {
    val shown = animateFloatAsState(if (dimmed) DIMMED else 1f, tween(OmnixTheme.motion.contentFadeMs), label = "omnixDimmed")
    graphicsLayer { alpha = shown.value }
}

/** Один значок превращается в другой: «пауза» в «играть», «скопировать» в галочку. */
@Composable
fun OmnixSwapIcon(
    icon: ImageVector,
    tint: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = null
) {
    val motion = OmnixTheme.motion
    AnimatedContent(
        targetState = icon,
        modifier = modifier,
        transitionSpec = { motion.pop() togetherWith motion.unpop() },
        contentAlignment = Alignment.Center,
        label = "omnixSwapIcon"
    ) { shown ->
        // Описание только у пришедшего значка: иначе в момент смены TalkBack слышит оба.
        Icon(shown, contentDescription.takeIf { shown == icon }, tint = tint, modifier = Modifier.size(size))
    }
}

/** Короткое значение, которое меняется на глазах: новое приезжает снизу, старое уходит вверх. */
@Composable
fun OmnixRollingText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val motion = OmnixTheme.motion
    AnimatedContent(
        targetState = text,
        modifier = modifier,
        transitionSpec = {
            val enter = fadeIn(tween(motion.contentFadeMs)) +
                slideInVertically(motion.snappy.spec(IntOffset.VisibilityThreshold)) { it / 2 }
            val exit = fadeOut(tween(motion.contentFadeMs)) +
                slideOutVertically(motion.snappy.spec(IntOffset.VisibilityThreshold)) { -it / 2 }
            enter togetherWith exit using SizeTransform(clip = false)
        },
        label = "omnixRollingText"
    ) { shown ->
        Text(text = shown, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Элемент, пришедший на глазах у человека: всплывает снизу и встаёт на место. [play] = false —
 * элемент уже был здесь (историю прокрутили назад), двигать его незачем. [origin] — откуда растёт:
 * свой пузырь из правого нижнего угла, ответ из левого.
 */
fun Modifier.omnixArrive(
    play: Boolean = true,
    delayMs: Int = 0,
    origin: TransformOrigin = TransformOrigin.Center,
    fromScale: Float = ARRIVE_SCALE,
    rise: Dp = ARRIVE_RISE
): Modifier = composed {
    val motion = OmnixTheme.motion
    val moves = play && !OmnixTheme.reducedMotion
    val progress = remember { Animatable(if (moves) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs.toLong())
        progress.animateTo(1f, motion.arrive.spec())
    }
    graphicsLayer {
        val shown = progress.value
        if (shown == 1f) return@graphicsLayer
        // Длинный ответ не копируется в отдельный буфер ради прозрачности: на слабом телефоне это пропуск кадров.
        compositingStrategy = CompositingStrategy.ModulateAlpha
        alpha = (shown * ARRIVE_FADE).coerceIn(0f, 1f)
        translationY = (1f - shown) * rise.toPx()
        val scale = fromScale + (1f - fromScale) * shown
        scaleX = scale
        scaleY = scale
        transformOrigin = origin
    }
}

private const val POP_SCALE = 0.6f
private const val BREATHE_SCALE = 1.08f
private const val DIMMED = 0.35f
private const val ARRIVE_SCALE = 0.96f
private const val ARRIVE_FADE = 1.6f
private val ARRIVE_RISE = 20.dp
