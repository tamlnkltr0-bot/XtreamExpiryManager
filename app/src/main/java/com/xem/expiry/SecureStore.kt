package com.xem.expiry

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureStore(context: Context) {
    /** Raised when a stored payload exists but cannot be decrypted or parsed. */
    class DataReadException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private val prefs = context.getSharedPreferences("xem_secure", Context.MODE_PRIVATE)
    private val alias = "xem_playlist_key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return gen.generateKey()
    }

    fun load(): MutableList<Playlist> {
        val encoded = prefs.getString("payload", null) ?: return mutableListOf()
        return try {
            val raw = Base64.decode(encoded, Base64.NO_WRAP)
            require(raw.size > 12) { "Stored payload is too short" }
            val iv = raw.copyOfRange(0, 12)
            val encrypted = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            val array = JSONArray(String(cipher.doFinal(encrypted), Charsets.UTF_8))
            MutableList(array.length()) { i ->
                val o = array.getJSONObject(i)
                Playlist(o.getString("id"), o.getString("name"), o.getString("server"),
                    o.getString("username"), o.getString("password"), o.optString("status", "Not checked"),
                    if (o.isNull("expiry")) null else o.optLong("expiry"),
                    o.optString("active", "—"), o.optString("max", "—"),
                    if (o.isNull("checked")) null else o.optLong("checked"))
            }
        } catch (e: Exception) {
            // Do not silently return an empty list: that would let the next save overwrite
            // the only copy of the user's (possibly recoverable) encrypted data.
            throw DataReadException("Stored playlist data could not be decrypted or parsed", e)
        }
    }

    fun save(items: List<Playlist>) {
        val array = JSONArray()
        items.forEach { p ->
            array.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("server", p.server)
                put("username", p.username); put("password", p.password); put("status", p.status)
                put("expiry", p.expiry ?: JSONObject.NULL); put("active", p.activeConnections)
                put("max", p.maxConnections); put("checked", p.lastChecked ?: JSONObject.NULL)
            })
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(array.toString().toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        prefs.edit().putString("payload", Base64.encodeToString(packed, Base64.NO_WRAP)).apply()
    }
}
