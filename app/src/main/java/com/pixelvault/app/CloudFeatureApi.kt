package com.pixelvault.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Authenticated Supabase REST/Storage helpers for features 3-5.
 * Call from Dispatchers.IO. Pass the current Supabase Auth access token; never pass service-role keys.
 * Message payloads and backup bytes must already be encrypted on the device.
 */
internal class CloudFeatureApi(
    private val projectUrl: String = SupabaseConfig.PROJECT_URL,
    private val publishableKey: String = SupabaseConfig.PUBLISHABLE_KEY
) {
    private fun request(method: String, path: String, accessToken: String, body: ByteArray? = null,
                       contentType: String = "application/json", prefer: String? = null): ByteArray {
        require(accessToken.isNotBlank()) { "Sign in to PIXEL VAULT first" }
        val connection = (URL(projectUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", contentType)
            setRequestProperty("Accept", "application/json")
            if (prefer == "x-upsert: true") setRequestProperty("x-upsert", "true")
            else if (prefer != null) setRequestProperty("Prefer", prefer)
            if (body != null) doOutput = true
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { input ->
                val out = ByteArrayOutputStream(); input.copyTo(out); out.toByteArray()
            } ?: ByteArray(0)
            if (code !in 200..299) throw IllegalStateException("Supabase request failed ($code): ${bytes.toString(Charsets.UTF_8).take(500)}")
            return bytes
        } finally { connection.disconnect() }
    }

    fun registerDevice(accessToken: String, userId: String, label: String, fingerprint: String): JSONArray {
        val row = JSONObject().put("user_id", userId).put("device_label", label.take(80)).put("device_fingerprint", fingerprint)
        val encoded = java.net.URLEncoder.encode(fingerprint, "UTF-8")
        request("POST", "/rest/v1/pv_devices?on_conflict=user_id,device_fingerprint", accessToken,
            row.toString().toByteArray(), prefer = "resolution=merge-duplicates,return=representation")
        return JSONArray(request("GET", "/rest/v1/pv_devices?select=id,device_label,device_fingerprint,created_at,last_seen_at&device_fingerprint=eq.$encoded", accessToken).toString(Charsets.UTF_8))
    }

    fun listDevices(accessToken: String): JSONArray = JSONArray(
        request("GET", "/rest/v1/pv_devices?select=id,device_label,created_at,last_seen_at&order=last_seen_at.desc", accessToken).toString(Charsets.UTF_8))

    fun sendEncryptedMessage(accessToken: String, userId: String, encryptedBodyBase64: String, deviceId: String? = null): JSONArray {
        require(userId.isNotBlank()) { "Missing signed-in user ID" }
        val row = JSONObject().put("user_id", userId).put("body", encryptedBodyBase64)
        if (!deviceId.isNullOrBlank()) row.put("device_id", deviceId)
        val result = request("POST", "/rest/v1/pv_messages", accessToken, row.toString().toByteArray(),
            prefer = "return=representation")
        return JSONArray(result.toString(Charsets.UTF_8))
    }

    fun fetchEncryptedMessages(accessToken: String, afterIso: String? = null): JSONArray {
        val after = if (afterIso.isNullOrBlank()) "" else "&created_at=gt." + URLEncoder.encode(afterIso, "UTF-8")
        return JSONArray(request("GET", "/rest/v1/pv_messages?select=id,device_id,body,created_at&deleted_at=is.null&order=created_at.asc&limit=500$after", accessToken).toString(Charsets.UTF_8))
    }

    fun uploadEncryptedBackup(accessToken: String, userId: String, encryptedBackup: ByteArray) {
        require(encryptedBackup.isNotEmpty()) { "Backup is empty" }
        require(encryptedBackup.size <= 500 * 1024 * 1024) { "Backup exceeds 500 MB limit" }
        val path = "/storage/v1/object/pv-encrypted-backups/${URLEncoder.encode(userId, "UTF-8")}/vault-backup.pvlt"
        request("POST", path, accessToken, encryptedBackup, "application/octet-stream", "x-upsert: true")
    }

    fun downloadEncryptedBackup(accessToken: String, userId: String): ByteArray {
        val path = "/storage/v1/object/pv-encrypted-backups/${URLEncoder.encode(userId, "UTF-8")}/vault-backup.pvlt"
        return request("GET", path, accessToken, contentType = "application/octet-stream")
    }
}
