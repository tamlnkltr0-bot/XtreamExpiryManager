package com.xem.expiry

data class Playlist(
    val id: String,
    var name: String,
    var server: String,
    var username: String,
    var password: String,
    var status: String = "Not checked",
    var expiry: Long? = null,
    var activeConnections: String = "—",
    var maxConnections: String = "—",
    var lastChecked: Long? = null
) {
    fun daysRemaining(now: Long = System.currentTimeMillis() / 1000): Long? =
        expiry?.let { (it - now) / 86400 }
}
