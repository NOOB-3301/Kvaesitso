package de.mm20.launcher2.contacts

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.net.toUri
import de.mm20.launcher2.search.contact.CustomContactAction

/** Pure helpers for WhatsApp / WhatsApp Business contact data rows. */
object WhatsAppContacts {
    enum class Kind(val suffix: String, val label: String) {
        Chat("profile", "Chat on WhatsApp"),
        Voice("voip.call", "WhatsApp voice call"),
        Video("video.call", "WhatsApp video call"),
    }

    private const val Prefix = "vnd.android.cursor.item/vnd.com.whatsapp"

    fun isBusiness(mimeOrPackage: String?) = mimeOrPackage?.contains("w4b") == true

    /** Maps "...vnd.com.whatsapp[.w4b].<profile|voip.call|video.call>" to its kind, else null. */
    fun kindOf(mimeType: String?): Kind? {
        if (mimeType == null || !mimeType.startsWith(Prefix)) return null
        val rest = mimeType.removePrefix(Prefix).removePrefix(".w4b").removePrefix(".")
        return Kind.entries.firstOrNull { it.suffix == rest }
    }

    fun label(kind: Kind, business: Boolean) =
        if (business) kind.label.replace("WhatsApp", "WhatsApp Business") else kind.label

    /** "919876543210@s.whatsapp.net" -> "919876543210"; null if no digits. */
    fun jidToDigits(jid: String?): String? =
        jid?.substringBefore('@')?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() }

    /** Sort key: WhatsApp (chat, voice, video) first, then everything else in original order. */
    fun sortKey(a: CustomContactAction) = kindOf(a.mimeType)?.ordinal ?: Int.MAX_VALUE

    /** Launches the data row in WhatsApp; falls back to wa.me. Never throws. */
    fun launch(context: Context, action: CustomContactAction, fallbackPhone: String?) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(action.uri, action.mimeType)
            .setPackage(action.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
            return
        } catch (e: Exception) {
        }
        val digits = try {
            context.contentResolver.query(
                action.uri, arrayOf(ContactsContract.Data.DATA1), null, null, null
            )?.use { if (it.moveToFirst()) jidToDigits(it.getString(0)) else null }
        } catch (e: Exception) {
            null
        } ?: fallbackPhone?.filter { it.isDigit() }?.takeIf { it.isNotEmpty() } ?: return
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, "https://wa.me/$digits".toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
        }
    }
}
