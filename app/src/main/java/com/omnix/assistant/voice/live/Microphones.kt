package com.omnix.assistant.voice.live

import androidx.annotation.StringRes
import com.omnix.assistant.R

/** Почему слушает телефон, а не выбранный микрофон. */
enum class MicNotice(@StringRes val text: Int) {
    /** Наушник не подключён или отключился посреди разговора. */
    NO_HEADSET(R.string.omnix_translator_mic_no_headset),

    /** Наушник подключён, но его микрофон не включился или замолчал. */
    EARBUD_SILENT(R.string.live_ear_earbud_unavailable),

    /** По отдельности слышно оба, а вместе Android пишет только с одного. */
    ONE_AT_A_TIME(R.string.live_ear_dual_unavailable)
}

/** Микрофоны телефона и наушника; отдельно от Android, чтобы выбор проверялся тестом. */
internal interface Microphones {
    fun hasHeadset(): Boolean

    /** Режим гарнитуры: без него микрофон наушника молчит. */
    fun headsetMode(on: Boolean)
    fun openPhone(): Boolean

    /** true — запись открыта и правда идёт с наушника. */
    fun openEarbud(): Boolean

    /** Обе записи идут, и каждая со своего микрофона. */
    fun eachOnItsOwn(): Boolean
    fun close()
}

/** Открывает выбранный микрофон, а не вышло — телефон, и называет настоящую причину. null — не слышно ничем. */
internal fun Microphones.open(chosen: LiveMicMode): LiveAudioCapture.Started? {
    if (chosen != LiveMicMode.PHONE && hasHeadset()) {
        headsetMode(true)
        val refused = (if (chosen == LiveMicMode.BOTH) refusedBoth() else refusedEarbud())
            ?: return LiveAudioCapture.Started(chosen)
        close()
        return phone(refused)
    }
    return phone(MicNotice.NO_HEADSET.takeIf { chosen != LiveMicMode.PHONE })
}

/** Почему замолчал наушник, который только что слушал. */
internal fun Microphones.whyEarbudSilent(): MicNotice = if (hasHeadset()) MicNotice.EARBUD_SILENT else MicNotice.NO_HEADSET

private fun Microphones.phone(notice: MicNotice?): LiveAudioCapture.Started? {
    headsetMode(false)
    return if (openPhone()) LiveAudioCapture.Started(LiveMicMode.PHONE, notice) else null
}

private fun Microphones.refusedEarbud(): MicNotice? = if (openEarbud()) null else whyEarbudSilent()

private fun Microphones.refusedBoth(): MicNotice? {
    if (openPhone() && openEarbud() && eachOnItsOwn()) return null
    // Виноват наушник или пара, видно, только если открыть его одного и добавить телефон ещё раз.
    close()
    return refusedEarbud() ?: MicNotice.ONE_AT_A_TIME.takeUnless { openPhone() && eachOnItsOwn() }
}
