package com.omnix.assistant.agent.messages

import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dagger.hilt.android.qualifiers.ApplicationContext
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton

/** Уведомление в шторке: от какого приложения и что в нём написано. */
data class ShadeNotification(val app: String, val title: String, val text: String)

/** Шторка уведомлений (за интерфейсом — для JVM-тестов). */
interface NotificationShade {
    /** Что можно смахнуть, новые первыми; null — телефон ещё не подключил OMNIX к уведомлениям. */
    fun current(): List<ShadeNotification>?

    /** @return false — доступа к шторке сейчас нет. */
    fun clear(): Boolean
}

/** Работает через [OmnixNotificationListener]: доступ к уведомлениям человек уже дал для сообщений. */
@Singleton
class AndroidNotificationShade @Inject constructor(@ApplicationContext private val context: Context) : NotificationShade {

    override fun current(): List<ShadeNotification>? {
        val shade = connected() ?: return null
        return try {
            shade.activeNotifications.orEmpty().sortedByDescending { it.postTime }.mapNotNull(::describe).distinct()
        } catch (e: SecurityException) {
            null
        }
    }

    override fun clear(): Boolean {
        val shade = connected() ?: return false
        return try {
            shade.cancelAllNotifications()
            true
        } catch (e: SecurityException) {
            false
        }
    }

    /** Музыка, загрузки и сам OMNIX висят постоянно: это не новости. */
    private fun describe(sbn: StatusBarNotification): ShadeNotification? {
        val notification = sbn.notification ?: return null
        if (!sbn.isClearable || sbn.packageName == context.packageName) return null
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val title = notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = notification.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        return if (title.isEmpty() && text.isEmpty()) null else ShadeNotification(appName(sbn.packageName), title, text)
    }

    private fun appName(pkg: String): String = try {
        context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() }
    } catch (e: PackageManager.NameNotFoundException) {
        pkg.substringAfterLast('.')
    }

    companion object {
        private var listener = WeakReference<NotificationListenerService>(null)

        internal fun attach(service: NotificationListenerService?) {
            listener = WeakReference(service)
        }

        private fun connected(): NotificationListenerService? = listener.get()
    }
}
