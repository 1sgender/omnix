package com.omnix.assistant.agent.station

import android.content.Context
import android.content.SharedPreferences
import com.omnix.assistant.core.security.SecurePrefs
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Файлы дополнения из `assets/station`: архив собирается на телефоне, второй копии в проекте нет. */
class ZippedStationPackage(private val open: (String) -> InputStream) : StationPackage {

    override fun plugin(): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            for (name in FILES) {
                zip.putNextEntry(ZipEntry(name))
                open(name).use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }.toByteArray()

    override fun wakeWord(): ByteArray = open("omni.bin").use { it.readBytes() }

    private companion object {
        val FILES = listOf("plugin.json", "main.lua", "icon.svg")
    }
}

/** В зашифрованных настройках телефона, как пароль почты. */
@Singleton
class SecureStationStore @Inject constructor(@ApplicationContext private val context: Context) : StationStore {

    private val prefs: SharedPreferences by lazy { SecurePrefs.open(context, "omnix_station") }

    override var lastPassword: String?
        get() = prefs.getString(LAST, null)
        set(value) = prefs.edit().putString(LAST, value).apply()

    override fun password(stationId: String): String? = prefs.getString(OF + stationId, null)

    override fun savePassword(stationId: String, password: String) = prefs.edit().putString(OF + stationId, password).apply()

    override fun forget(stationId: String) = prefs.edit().remove(OF + stationId).apply()

    private companion object {
        const val LAST = "password"
        const val OF = "password_"
    }
}

@Module
@InstallIn(SingletonComponent::class)
object StationModule {

    @Provides
    @Singleton
    fun api(impl: HttpStationApi): StationApi = impl

    @Provides
    @Singleton
    fun store(impl: SecureStationStore): StationStore = impl

    @Provides
    @OptIn(ExperimentalCoroutinesApi::class)
    fun finder(network: AndroidStationNetwork): StationFinder =
        StationFinder(network, Dispatchers.IO.limitedParallelism(StationFinder.PARALLEL))

    @Provides
    fun setup(@ApplicationContext context: Context, network: AndroidStationNetwork, api: StationApi, store: StationStore): StationSetup =
        StationSetup(network, api, ZippedStationPackage { context.assets.open("station/$it") }, store, Dispatchers.IO)
}
