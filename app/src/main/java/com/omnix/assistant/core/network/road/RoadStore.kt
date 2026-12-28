package com.omnix.assistant.core.network.road

import android.content.Context
import android.content.SharedPreferences
import com.omnix.assistant.BuildConfig
import com.omnix.assistant.core.security.SecurePrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Ссылка VPN и последний список серверов. */
interface RoadStore {
    /** Человек вставил свою ссылку: она важнее встроенной. */
    val own: Boolean

    /** Адрес списка серверов; null — список задан самой ссылкой или ссылки нет. */
    val subscription: String?
    val servers: List<String>

    /** Когда список обновился, мс с 1970 года. */
    val updatedAt: Long

    fun use(link: RoadLink)
    fun forget()

    /** [subscription] — откуда список: за время загрузки человек мог вставить другую ссылку. */
    fun update(subscription: String, servers: List<String>)
}

/** Ссылка даёт доступ к чужому платному VPN, поэтому лежит только в зашифрованных настройках. */
@Singleton
class SecureRoadStore @Inject constructor(@ApplicationContext private val context: Context) : RoadStore {

    private val prefs: SharedPreferences by lazy { SecurePrefs.open(context, "omnix_road") }

    override val own: Boolean get() = prefs.contains(LINK) || (prefs.contains(SERVERS) && !prefs.contains(SOURCE))

    override val subscription: String?
        get() = if (own) prefs.getString(LINK, null) else BuildConfig.OMNIX_ROAD_LINK.ifEmpty { null }

    /** Список от прежней ссылки не подходит: её могли убрать или заменить в новой сборке. */
    override val servers: List<String>
        get() = if (prefs.getString(SOURCE, null) == subscription) prefs.getString(SERVERS, null)?.lines().orEmpty() else emptyList()

    override val updatedAt: Long get() = if (servers.isEmpty()) 0 else prefs.getLong(UPDATED, 0)

    override fun use(link: RoadLink) {
        val edit = prefs.edit().clear()
        when (link) {
            is RoadLink.Subscription -> edit.putString(LINK, link.url)
            is RoadLink.Servers -> edit.putString(SERVERS, link.links.joinToString("\n"))
        }
        edit.apply()
    }

    override fun forget() = prefs.edit().clear().apply()

    override fun update(subscription: String, servers: List<String>) {
        if (subscription != this.subscription) return
        prefs.edit()
            .putString(SOURCE, subscription)
            .putString(SERVERS, servers.joinToString("\n"))
            .putLong(UPDATED, System.currentTimeMillis())
            .apply()
    }

    private companion object {
        const val LINK = "link"
        const val SOURCE = "source"
        const val SERVERS = "servers"
        const val UPDATED = "updated"
    }
}
