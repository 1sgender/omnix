package com.omnix.assistant.core.notification

import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import com.omnix.assistant.R

/**
 * Единый вид уведомлений OMNIX (владелец 13.12: «перерисуй все уведомления, сделай
 * красиво»): свой монохромный знак вместо системных значков Android, серебристый
 * акцент бренда (читается и в светлой, и в тёмной шторке), заголовок — суть, без
 * «OMNIX Voice Service», время показываем только там, где оно что-то значит.
 */
object OmnixNotificationStyle {

    /** Серебро бренда: одна и та же нить на значке и названии приложения в шторке. */
    const val ACCENT: Int = 0xFF9C9CA3.toInt()

    @DrawableRes
    val MARK: Int = R.drawable.ic_stat_omnix

    /** Знак, акцент, без лишнего «когда». [icon] — свой значок события (будильник, нота). */
    fun NotificationCompat.Builder.omnix(@DrawableRes icon: Int = MARK, showWhen: Boolean = false): NotificationCompat.Builder =
        setSmallIcon(icon)
            .setColor(ACCENT)
            .setShowWhen(showWhen)
}
