package com.xem.expiry

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object XtreamChecker {
    fun check(context: Context, p: Playlist, allowHttp: Boolean = false): Playlist {
        val base = p.server.trim().trimEnd('/')
        val isHttps = base.startsWith("https://", ignoreCase = true)
        val isHttp = base.startsWith("http://", ignoreCase = true)
        require(isHttps || (allowHttp && isHttp)) {
            if (isHttp) context.getString(R.string.error_http_blocked)
            else context.getString(R.string.error_url_scheme)
        }
        val user = URLEncoder.encode(p.username, "UTF-8")
        val pass = URLEncoder.encode(p.password, "UTF-8")
        val endpoint = "$base/player_api.php?username=$user&password=$pass"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "XtreamExpiryManager/1.0")
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException(context.getString(R.string.error_http_code, code))
            }
            if (body.isBlank()) throw IllegalStateException(context.getString(R.string.error_empty_response))

            val root = try { JSONObject(body) } catch (_: Exception) {
                throw IllegalStateException(context.getString(R.string.error_invalid_json))
            }
            val info = root.optJSONObject("user_info")
                ?: throw IllegalStateException(context.getString(R.string.error_no_user_info))

            // Provider status values are protocol constants; compare in English, display locally.
            val status = info.optString("status", "Unknown")
            val expiryValue = info.opt("exp_date")
            val expiry = when (expiryValue) {
                is Number -> expiryValue.toLong()
                is String -> expiryValue.toLongOrNull()
                else -> null
            }
            p.expiry = expiry?.takeIf { it > 0 }
            p.status = when {
                status.equals("Active", true) && p.expiry != null -> context.getString(R.string.status_active)
                status.equals("Active", true) -> context.getString(R.string.status_active_no_expiry)
                status.equals("Disabled", true) -> context.getString(R.string.status_disabled)
                else -> status.ifBlank { context.getString(R.string.status_unknown) }
            }
            p.activeConnections = info.optString("active_cons", "—")
            p.maxConnections = info.optString("max_connections", "—")
            p.lastChecked = System.currentTimeMillis() / 1000
            return p
        } finally {
            conn.disconnect()
        }
    }
}
