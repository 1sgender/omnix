package com.omnix.assistant.core.clip

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Имя «OMNIX» для своих наушников в Bluetooth-списке телефона (владелец 2026-12-07).
 *
 * Сами наушники называются как с завода (у пары Q87 — «TWS»): имя в их прошивке без
 * заводской доработки не поменять. Android хранит для каждого сопряжённого устройства
 * своё имя (alias): его видно в настройках Bluetooth, шторке и плеерах. Менять его
 * стороннему приложению можно только после разрешения «OMNIX управляет этими
 * наушниками» (Companion Device Manager) — один системный диалог на пару.
 * Работает на Android 13+; на старых телефонах кнопки нет.
 */
@Singleton
class EarbudNaming @Inject constructor(@ApplicationContext private val context: Context) {

    sealed interface Request {
        /** Показать системный диалог разрешения ([IntentSender] запускает экран). */
        data class Confirm(val sender: IntentSender) : Request
        /** Разрешение уже есть или получено: имя можно ставить. */
        data object Ready : Request
        data object Unavailable : Request
    }

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** Пара уже называется «OMNIX» на этом телефоне. */
    @SuppressLint("MissingPermission") // BLUETOOTH_CONNECT проверяет canConnect()
    fun isNamed(address: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !canConnect()) return false
        return runCatching { device(address)?.alias == NAME }.getOrDefault(false)
    }

    /**
     * Просит разрешение на пару [address]. Если оно уже есть — сразу [Request.Ready];
     * иначе [onResult] получит [Request.Confirm] с диалогом системы.
     */
    fun requestAccess(address: String, onResult: (Request) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return onResult(Request.Unavailable)
        requestAccessApi33(address, onResult)
    }

    /** Разрешение на пару уже выдано раньше (без диалога). */
    fun isAuthorized(address: String): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isAssociatedApi33(address)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun isAssociatedApi33(address: String): Boolean = runCatching {
        context.getSystemService(CompanionDeviceManager::class.java)?.myAssociations.orEmpty()
            .any { it.deviceMacAddress?.toString().equals(address, ignoreCase = true) }
    }.getOrDefault(false)

    /** Ставит имя «OMNIX». false — нет разрешения или система отказала. */
    fun applyName(address: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return applyNameApi33(address)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestAccessApi33(address: String, onResult: (Request) -> Unit) {
        val cdm = context.getSystemService(CompanionDeviceManager::class.java)
            ?: return onResult(Request.Unavailable)
        if (isAssociatedApi33(address)) return onResult(Request.Ready)
        val request = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(address.uppercase()).build())
            .setSingleDevice(true)
            .build()
        runCatching {
            cdm.associate(request, context.mainExecutor, object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(intentSender: IntentSender) =
                    onResult(Request.Confirm(intentSender))

                override fun onAssociationCreated(associationInfo: AssociationInfo) =
                    onResult(Request.Ready)

                override fun onFailure(error: CharSequence?) {
                    Log.w(TAG, "association failed: $error")
                    onResult(Request.Unavailable)
                }
            })
        }.onFailure {
            Log.w(TAG, "associate() rejected: ${it.javaClass.simpleName}")
            onResult(Request.Unavailable)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun applyNameApi33(address: String): Boolean {
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        val code = runCatching { device(address)?.setAlias(NAME) }
            .onFailure { Log.w(TAG, "setAlias failed: ${it.javaClass.simpleName}") }
            .getOrNull()
        return code == BluetoothStatusCodes.SUCCESS
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun canConnect(): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun device(address: String): BluetoothDevice? =
        context.getSystemService(BluetoothManager::class.java)?.adapter
            ?.takeIf { BluetoothAdapter.checkBluetoothAddress(address.uppercase()) }
            ?.getRemoteDevice(address.uppercase())

    companion object {
        const val NAME = "OMNIX"
        private const val TAG = "EarbudNaming"
    }
}
