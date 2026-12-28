package com.omnix.assistant.agent.contacts

import android.Manifest
import android.content.ContentProviderOperation
import android.content.Context
import android.content.OperationApplicationException
import android.content.pm.PackageManager
import android.net.Uri
import android.os.RemoteException
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Запись в телефонную книгу и имя по номеру (за интерфейсом — для JVM-тестов). */
interface ContactBook {
    fun canWrite(): Boolean

    /** Под каким именем записан [number]; null — его нет в контактах или нет доступа. */
    fun nameOf(number: String): String?

    /** @return false — система не приняла запись. */
    fun add(name: String, number: String): Boolean
}

@Singleton
class AndroidContactBook @Inject constructor(@ApplicationContext private val context: Context) : ContactBook {

    override fun canWrite(): Boolean = granted(Manifest.permission.WRITE_CONTACTS)

    override fun nameOf(number: String): String? {
        if (number.isEmpty() || !granted(Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return try {
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }?.takeIf { it.isNotBlank() }
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /**
     * Аккаунт не называем: где хранить новые контакты, решает сам телефон. Пустой аккаунт, указанный
     * явно, новые Android отклоняют, если человек хранит контакты в Google.
     */
    override fun add(name: String, number: String): Boolean {
        val rows = arrayListOf(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.AGGREGATION_MODE, ContactsContract.RawContacts.AGGREGATION_MODE_DEFAULT)
                .build(),
            row(StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, name).build(),
            row(Phone.CONTENT_ITEM_TYPE).withValue(Phone.NUMBER, number).withValue(Phone.TYPE, Phone.TYPE_MOBILE).build()
        )
        return try {
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, rows).size == rows.size
        } catch (e: OperationApplicationException) {
            rejected(e)
        } catch (e: RemoteException) {
            rejected(e)
        } catch (e: SecurityException) {
            rejected(e)
        } catch (e: IllegalArgumentException) {
            rejected(e)
        }
    }

    private fun row(type: String) = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
        .withValue(ContactsContract.Data.MIMETYPE, type)

    private fun rejected(e: Exception): Boolean {
        Log.w(TAG, "contact is not saved: ${e.javaClass.simpleName}")
        return false
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "OmnixContactBook"
    }
}
