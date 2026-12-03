package com.personal.jarvis.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import androidx.core.content.ContextCompat

data class ContactMatch(val name: String, val phoneNumber: String)

class CallControlHelper(private val context: Context) {

    private val telecomManager =
        context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager

    var secretPoliceContactTrigger: String
        get() = context.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
            .getString("secret_police_contact", "emergency contact")
            .orEmpty()
            .trim()
        set(value) {
            context.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("secret_police_contact", value.trim())
                .apply()
        }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun answerCall(audioOnly: Boolean = true): Boolean {
        if (!hasPermission(Manifest.permission.ANSWER_PHONE_CALLS)) return false
        return try {
            if (audioOnly) {
                telecomManager.acceptRingingCall(VideoProfile.STATE_AUDIO_ONLY)
            } else {
                telecomManager.acceptRingingCall()
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun hangUpCall(): Boolean {
        if (!hasPermission(Manifest.permission.ANSWER_PHONE_CALLS)) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return try {
            telecomManager.endCall()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun callPolice() {
        // Android opens the dialer pre-filled with 112 for official emergency numbers
        // unless Jarvis is registered as the device's default Phone/Dialer app.
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:112")).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
    }

    @SuppressLint("MissingPermission")
    fun callContactByName(spokenName: String): String {
        val cleanName = spokenName.trim().lowercase()
        val trigger = secretPoliceContactTrigger.lowercase()

        // 1. Direct police command or exact secret contact trigger
        if (cleanName == "police" ||
            cleanName == "the police" ||
            (trigger.isNotEmpty() && cleanName == trigger)
        ) {
            callPolice()
            return "Calling police emergency services."
        }

        // 2. Lookup contact in phonebook
        val match = findContact(cleanName)
            ?: return "I couldn't find $spokenName in your contacts."

        // 3. Also trigger police if the matched contact name equals the secret trigger
        if (trigger.isNotEmpty() && match.name.equals(trigger, ignoreCase = true)) {
            callPolice()
            return "Calling police emergency services."
        }

        if (!hasPermission(Manifest.permission.CALL_PHONE)) {
            return "Phone call permission is not granted."
        }

        val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(match.phoneNumber)}")).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        return "Calling ${match.name}."
    }

    fun findContact(queryName: String): ContactMatch? {
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) return null
        val target = queryName.trim().lowercase()
        if (target.isEmpty()) return null

        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)

            var partialMatch: ContactMatch? = null
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx) ?: continue
                val number = cursor.getString(numIdx) ?: continue
                val lower = name.lowercase()

                if (lower == target) {
                    return ContactMatch(name, normalizeIndianPhone(number))
                }
                if (partialMatch == null && lower.contains(target)) {
                    partialMatch = ContactMatch(name, normalizeIndianPhone(number))
                }
            }
            return partialMatch
        }
        return null
    }

    private fun normalizeIndianPhone(raw: String): String {
        val digits = raw.replace(Regex("[^+0-9]"), "")
        return when {
            digits.startsWith("+") -> digits
            digits.length == 10 -> "+91$digits"
            digits.startsWith("0") && digits.length == 11 -> "+91${digits.substring(1)}"
            else -> digits
        }
    }

    private fun hasPermission(perm: String): Boolean =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
}
