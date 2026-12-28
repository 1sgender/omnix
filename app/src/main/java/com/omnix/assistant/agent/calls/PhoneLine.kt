package com.omnix.assistant.agent.calls

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Звонок, который идёт сейчас: ответить или положить трубку (за интерфейсом — для JVM-тестов). */
interface PhoneLine {
    fun canControl(): Boolean
    fun isRinging(): Boolean
    fun answer(): Boolean

    /** @return false — разговора или входящего звонка сейчас нет. */
    fun hangUp(): Boolean
}

@Singleton
class AndroidPhoneLine @Inject constructor(@ApplicationContext private val context: Context) : PhoneLine {

    private val telecom: TelecomManager? get() = context.getSystemService(TelecomManager::class.java)

    override fun canControl(): Boolean = PERMISSIONS.all(::granted)

    @Suppress("DEPRECATION")
    override fun isRinging(): Boolean = try {
        context.getSystemService(TelephonyManager::class.java)?.callState == TelephonyManager.CALL_STATE_RINGING
    } catch (e: SecurityException) {
        false
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    override fun answer(): Boolean = canControl() && try {
        telecom?.acceptRingingCall()
        telecom != null
    } catch (e: SecurityException) {
        false
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    override fun hangUp(): Boolean = canControl() && try {
        telecom?.endCall() == true
    } catch (e: SecurityException) {
        false
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        /** Второе нужно, чтобы знать, звонит ли телефон: иначе «взял трубку» было бы неправдой. */
        val PERMISSIONS = listOf(Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE)
    }
}
