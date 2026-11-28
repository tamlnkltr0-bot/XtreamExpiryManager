package com.xem.expiry

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class ExpiryWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val store = SecureStore(applicationContext)
        val playlists = try {
            store.load()
        } catch (_: SecureStore.DataReadException) {
            // Corrupt data cannot be repaired by retrying the job.
            return Result.failure()
        }
        if (playlists.isEmpty()) return Result.success()

        val allowHttp = applicationContext.getSharedPreferences("xem_settings", Context.MODE_PRIVATE)
            .getBoolean("allow_http", false)
        var failures = 0
        playlists.forEach { playlist ->
            try {
                XtreamChecker.check(applicationContext, playlist, allowHttp)
                notifyIfDue(playlist)
            } catch (_: Exception) {
                failures++
                playlist.status = applicationContext.getString(R.string.status_background_failed)
                playlist.lastChecked = System.currentTimeMillis() / 1000
            }
        }
        return try {
            store.save(playlists)
            if (failures == playlists.size) Result.retry() else Result.success()
        } catch (_: Exception) {
            Result.failure()
        }
    }

    private fun notifyIfDue(p: Playlist) {
        val expiry = p.expiry ?: return
        val days = ((expiry - System.currentTimeMillis() / 1000) / 86400).toInt()
        // Use bands rather than exact-day matching because Android may delay background jobs.
        val alertBand = when {
            days <= 0 -> 0
            days <= 1 -> 1
            days <= 7 -> 7
            days <= 14 -> 14
            days <= 30 -> 30
            else -> return
        }

        val prefs = applicationContext.getSharedPreferences("xem_settings", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("notifications_enabled", true)) return

        val key = "notified_${p.id}_${expiry}_$alertBand"
        if (prefs.getBoolean(key, false)) return

        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "xem_expiry_alerts"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    channelId,
                    applicationContext.getString(R.string.notification_channel),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val title = when (alertBand) {
            0 -> applicationContext.getString(R.string.notify_expired, p.name)
            1 -> applicationContext.getString(R.string.notify_one_day, p.name)
            // Report the real remaining time: the band is only for scheduling/de-duplication.
            else -> applicationContext.getString(R.string.notify_days, p.name, days)
        }
        val date = SimpleDateFormat(
            applicationContext.getString(R.string.date_format), Locale.UK
        ).format(Date(expiry * 1000))
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(applicationContext.getString(R.string.notify_expiry_date, date))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        manager.notify(notificationId(p, alertBand), notification)
        prefs.edit().putBoolean(key, true).apply()
    }

    /** Stable, positive notification id derived from the playlist UUID and the alert band. */
    private fun notificationId(p: Playlist, alertBand: Int): Int {
        val seed = try {
            UUID.fromString(p.id).leastSignificantBits
        } catch (_: Exception) {
            p.id.hashCode().toLong()
        }
        val base = (seed xor (seed shr 32)).toInt() and 0x7fff_ffff
        return (base + alertBand * 7919) and 0x7fff_ffff
    }
}
