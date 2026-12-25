package com.omnix.assistant.presentation.design

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import kotlin.math.PI

/**
 * Пружина в понятиях iOS: [response] — период в секундах (меньше — быстрее), [damping] — 1 без
 * отскока, меньше — с отскоком. В отличие от движения по времени пружина подхватывает скорость
 * пальца и не дёргается, если цель сменилась на полпути.
 */
@Immutable
data class OmnixSpring(val response: Float, val damping: Float = 1f) {

    /** Движения нет вовсе: «Убрать анимацию» в настройках телефона. */
    val still: Boolean get() = response <= 0f

    val stiffness: Float get() = (2 * PI / response).let { (it * it).toFloat() }

    fun <T> spec(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        if (still) snap() else spring(damping, stiffness, visibilityThreshold)

    companion object {
        val Still = OmnixSpring(0f)
    }
}

/**
 * Motion tokens (§28, §29, §58, §59).
 *
 * Every animation must answer "what changed?". There are no decorative
 * particles, no spinning loaders, no giant waveforms. Durations live here so
 * that reduced motion can scale them globally.
 */
@Immutable
data class OmnixMotionTokens(
    /** Idle breathing cycle, one full in-out (§58: 4–6 s). */
    val breathingCycleMs: Int = 5200,
    /** Peak breathing scale — deliberately almost imperceptible (§15). */
    val breathingAmplitude: Float = 0.015f,

    /** State-to-state Core transformation: the object morphs, never remounts. */
    val stateTransitionMs: Int = 420,
    /** Colour cross-fade between states. */
    val colorTransitionMs: Int = 320,
    /** Progress-arc steps: smooth enough for a download, calm enough for a Core. */
    val arcStepMs: Int = 300,

    /** Audio-reactive follow: fast enough to feel live, slow enough to be calm. */
    val audioAttackMs: Int = 90,
    val audioReleaseMs: Int = 220,
    /** Amplitude-tick sampling: how often a live level lands in the history. */
    val amplitudeSampleMs: Int = 50,
    /** Recognizing tail: how long the ticks fade after audio states end. */
    val amplitudeTailMs: Int = 500,

    /** Thinking: slow internal progression, one revolution. */
    val thinkingCycleMs: Int = 2600,
    /**
     * Thinking pulse: a breathing-like scale/halo pulse ~4x faster than the
     * idle breath. The TEMPO difference — 5.2 s idle vs 1.3 s thinking — is
     * how the two states are told apart now that the palette is monochrome.
     */
    val thinkingPulseMs: Int = 1300,
    /** Peak pulse scale while thinking — a touch larger than the idle breath. */
    val thinkingPulseAmplitude: Float = 0.024f,
    /** Executing: controlled continuous motion. */
    val executingCycleMs: Int = 1600,
    /** Recognizing: subtle directional drift. */
    val recognizingCycleMs: Int = 2000,

    /** Success confirmation, then settle back to idle. */
    val successHoldMs: Int = 900,
    /** Error interruption — short, not an alarm. */
    val errorInterruptMs: Int = 260,
    /** Error emphasis: a sharp brightness flash that decays quickly. */
    val errorFlashMs: Int = 560,
    /** Error emphasis: peak scale jerk of the whole Core when an error lands. */
    val errorJerkAmplitude: Float = 0.05f,

    /** Screen / content transitions. */
    val screenEnterMs: Int = 260,
    val screenExitMs: Int = 200,
    val contentFadeMs: Int = 180,

    /** Ответ на палец: сжаться сразу, отпустить с лёгким отскоком. */
    val press: OmnixSpring = OmnixSpring(0.24f, 0.7f),
    /** Переключатели, указатель вкладки, выбранный вариант. */
    val snappy: OmnixSpring = OmnixSpring(0.32f, 0.82f),
    /** Большие поверхности: экраны, раскрытие блоков. Без отскока. */
    val smooth: OmnixSpring = OmnixSpring(0.4f),
    /** Маленькие отметки: галочка, круглая кнопка. */
    val bouncy: OmnixSpring = OmnixSpring(0.38f, 0.66f),
    /** Новое сообщение и другие элементы, пришедшие на глазах. */
    val arrive: OmnixSpring = OmnixSpring(0.46f, 0.8f),
    /** Нижняя шторка: быстро поднимается и мягко встаёт. */
    val sheet: OmnixSpring = OmnixSpring(0.42f, 0.9f),

    val standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f),
    val gentle: Easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f),
    val linear: Easing = LinearEasing
) {
    /**
     * Reduced-motion variant (§29): breathing and deformation are removed,
     * transitions are shortened. State remains legible through typography,
     * stroke and colour — never through motion alone.
     */
    fun reduced(): OmnixMotionTokens = copy(
        breathingAmplitude = 0f,
        stateTransitionMs = 120,
        colorTransitionMs = 120,
        arcStepMs = 0,
        audioAttackMs = 0,
        audioReleaseMs = 0,
        amplitudeSampleMs = 0,
        amplitudeTailMs = 0,
        thinkingCycleMs = 0,
        thinkingPulseMs = 0,
        thinkingPulseAmplitude = 0f,
        executingCycleMs = 0,
        recognizingCycleMs = 0,
        successHoldMs = 700,
        errorInterruptMs = 0,
        errorFlashMs = 0,
        errorJerkAmplitude = 0f,
        screenEnterMs = 100,
        screenExitMs = 80,
        contentFadeMs = 90,
        press = OmnixSpring.Still,
        snappy = OmnixSpring.Still,
        smooth = OmnixSpring.Still,
        bouncy = OmnixSpring.Still,
        arrive = OmnixSpring.Still,
        sheet = OmnixSpring.Still
    )
}

val OmnixMotion = OmnixMotionTokens()
