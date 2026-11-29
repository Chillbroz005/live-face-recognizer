package com.example.scanme

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class WhatsAppAlertHelper(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("scan_me_prefs", Context.MODE_PRIVATE)

    private val lastAlertSentMap = mutableMapOf<String, Long>()
    private val ALERT_COOLDOWN_MS = 30_000L

    companion object {
        private const val KEY_RECIPIENT_COUNT = "pref_wa_recipient_count"
        private const val KEY_RECIPIENT_PREFIX = "pref_wa_recipient_"
        private const val KEY_RECIPIENT_KEY_PREFIX = "pref_wa_recipient_key_"
        private const val KEY_CALLMEBOT_APIKEY = "pref_callmebot_apikey"
        private const val KEY_GREEN_INSTANCE = "pref_green_api_instance"
        private const val KEY_GREEN_TOKEN = "pref_green_api_token"
        private const val KEY_WA_ENABLED = "pref_wa_alerts_enabled"
        private const val KEY_PERSON_ALERT_PREFIX = "pref_person_alert_"
        private const val DEFAULT_PHONE = ""
        private const val DEFAULT_API_KEY = "6656254"
        private const val DEFAULT_GREEN_INSTANCE = "710722796355"
    }

    var isWhatsAppAlertsEnabled: Boolean
        get() = prefs.getBoolean(KEY_WA_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_WA_ENABLED, value).apply()

    var callMeBotApiKey: String
        get() = prefs.getString(KEY_CALLMEBOT_APIKEY, DEFAULT_API_KEY) ?: DEFAULT_API_KEY
        set(value) = prefs.edit().putString(KEY_CALLMEBOT_APIKEY, value.trim()).apply()

    var greenApiInstance: String
        get() = prefs.getString(KEY_GREEN_INSTANCE, DEFAULT_GREEN_INSTANCE) ?: DEFAULT_GREEN_INSTANCE
        set(value) = prefs.edit().putString(KEY_GREEN_INSTANCE, value.trim()).apply()

    var greenApiToken: String
        get() = prefs.getString(KEY_GREEN_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_GREEN_TOKEN, value.trim()).apply()

    fun getRecipientCount(): Int = prefs.getInt(KEY_RECIPIENT_COUNT, 1).coerceIn(1, 10)

    fun setRecipientCount(count: Int) {
        prefs.edit().putInt(KEY_RECIPIENT_COUNT, count.coerceIn(1, 10)).apply()
    }

    fun getRecipientNumber(index: Int): String {
        val defaultVal = if (index == 1) DEFAULT_PHONE else ""
        return prefs.getString("$KEY_RECIPIENT_PREFIX$index", defaultVal) ?: defaultVal
    }

    fun setRecipientNumber(index: Int, number: String) {
        prefs.edit().putString("$KEY_RECIPIENT_PREFIX$index", number.trim()).apply()
    }

    fun getRecipientApiKey(index: Int): String =
        prefs.getString("$KEY_RECIPIENT_KEY_PREFIX$index", "") ?: ""

    fun setRecipientApiKey(index: Int, key: String) {
        prefs.edit().putString("$KEY_RECIPIENT_KEY_PREFIX$index", key.trim()).apply()
    }

    fun getAllRecipientsWithKeys(): List<Pair<String, String>> {
        val count = getRecipientCount()
        val defaultKey = callMeBotApiKey
        return (1..count).mapNotNull { idx ->
            val phone = getRecipientNumber(idx)
            if (phone.isBlank()) null
            else phone to getRecipientApiKey(idx).ifBlank { defaultKey }
        }
    }

    fun getAllRecipients(): List<String> {
        val count = getRecipientCount()
        return (1..count)
            .map { getRecipientNumber(it) }
            .filter { it.isNotBlank() }
    }

    fun isPersonAlertEnabled(personName: String): Boolean =
        prefs.getBoolean("$KEY_PERSON_ALERT_PREFIX$personName", true)

    fun setPersonAlertEnabled(personName: String, enabled: Boolean) {
        prefs.edit().putBoolean("$KEY_PERSON_ALERT_PREFIX$personName", enabled).apply()
    }

    private fun sendSingleMessage(phone: String, apiKey: String, message: String): Pair<Boolean, String> {
        val cleanPhone = phone.replace("+", "").replace(" ", "").replace("-", "")
        val gInstance = greenApiInstance
        val gToken = greenApiToken

        return if (gInstance.isNotBlank() && gToken.isNotBlank()) {
            val url = URL("https://api.green-api.com/waInstance$gInstance/sendMessage/$gToken")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.doOutput = true
            val safeMsg = message.replace("\\", "\\\\").replace("\"", "\\\"")
            val payload = """{"chatId":"${cleanPhone}@c.us","message":"$safeMsg"}"""
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = try {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.bufferedReader()?.readText()?.take(120)?.trim() ?: ""
            } catch (_: Exception) { "" }
            conn.disconnect()
            (code in 200..299) to "+$cleanPhone (GreenAPI): HTTP $code${if (body.isNotEmpty()) " - $body" else ""}"
        } else {
            val encodedMsg = URLEncoder.encode(message, "UTF-8")
            val urlStr = if (apiKey.isNotBlank()) {
                "https://api.callmebot.com/whatsapp.php?phone=$cleanPhone&text=$encodedMsg&apikey=$apiKey"
            } else {
                "https://api.callmebot.com/whatsapp.php?phone=$cleanPhone&text=$encodedMsg"
            }
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.requestMethod = "GET"
            val code = conn.responseCode
            val body = try {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.bufferedReader()?.readText()?.take(120)?.trim() ?: ""
            } catch (_: Exception) { "" }
            conn.disconnect()
            (code in 200..299) to "+$cleanPhone (CallMeBot): HTTP $code${if (body.isNotEmpty()) " - $body" else ""}"
        }
    }

    fun sendTestAlert(onResult: (Boolean, String) -> Unit) {
        val recipients = getAllRecipientsWithKeys()
        if (recipients.isEmpty()) {
            onResult(false, "No recipient numbers configured.")
            return
        }
        val message = "ScanMe Test Alert: WhatsApp alerts are working!"
        CoroutineScope(Dispatchers.IO).launch {
            val results = mutableListOf<String>()
            var anySuccess = false
            for ((phone, apiKey) in recipients) {
                try {
                    val (ok, info) = sendSingleMessage(phone, apiKey, message)
                    if (ok) anySuccess = true
                    results.add(info)
                } catch (e: Exception) {
                    results.add("$phone: Error (${e.message})")
                }
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onResult(anySuccess, results.joinToString("\n"))
            }
        }
    }

    fun sendPersonDetectedAlert(personName: String, confidencePercent: Int) {
        if (!isWhatsAppAlertsEnabled) return
        val recipients = getAllRecipientsWithKeys()
        if (recipients.isEmpty()) return

        val now = System.currentTimeMillis()
        val lastSent = lastAlertSentMap[personName] ?: 0L
        if (now - lastSent < ALERT_COOLDOWN_MS) return
        lastAlertSentMap[personName] = now

        val message = "ScanMe Alert: $personName detected ($confidencePercent% match)."
        CoroutineScope(Dispatchers.IO).launch {
            for ((phone, apiKey) in recipients) {
                try {
                    sendSingleMessage(phone, apiKey, message)
                } catch (_: Exception) {
                }
            }
        }
    }
}
