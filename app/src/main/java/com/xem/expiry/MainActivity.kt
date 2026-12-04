package com.xem.expiry

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private val gold = Color.parseColor("#6173FF")
    private val bg = Color.rgb(9, 9, 9)
    private val panel = Color.rgb(25, 25, 25)
    private lateinit var store: SecureStore
    private val items = mutableListOf<Playlist>()
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var list: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var summary: TextView
    private lateinit var remoteStatus: TextView
    private lateinit var qrImage: ImageView
    private lateinit var headerActions: List<Button>
    private var navIndex = 0
    private var navTargets: List<Button> = emptyList()
    private var activeDialog: Dialog? = null
    private var remoteServer: RemoteInputServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = SecureStore(this)
        try {
            items.addAll(store.load())
        } catch (_: SecureStore.DataReadException) {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.error_data_read_title))
                .setMessage(getString(R.string.error_data_read_message))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        createNotificationChannel()
        requestNotificationPermissionIfNeeded()
        scheduleDailyChecks()
        buildUi()
        if (getSharedPreferences("xem_settings", MODE_PRIVATE).getBoolean("remote_input_enabled", false)) {
            startRemote()
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(34, 22, 34, 22)
        }
        // targetSdk 35 runs edge-to-edge; keep content clear of system bars.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(34 + bars.left, 22 + bars.top, 34 + bars.right, 22 + bars.bottom)
            insets
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val logoWidth = (170 * resources.displayMetrics.density).toInt()
        val logoHeight = (96 * resources.displayMetrics.density).toInt()
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.xem_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
        }, LinearLayout.LayoutParams(logoWidth, logoHeight).apply { rightMargin = 8 })
        val addButton = button(getString(R.string.button_add_playlist)) { showAddDialog() }
        val checkButton = button(getString(R.string.button_check_all)) { checkAll() }
        val settingsButton = button(getString(R.string.button_settings)) { showSettings() }
        headerActions = listOf(addButton, checkButton, settingsButton)
        // Android TV needs an explicit focus target and focus chain; otherwise some
        // firmware ignores DPAD/OK on the first screen.
        addButton.id = View.generateViewId()
        checkButton.id = View.generateViewId()
        settingsButton.id = View.generateViewId()
        addButton.nextFocusRightId = checkButton.id
        addButton.nextFocusLeftId = settingsButton.id
        checkButton.nextFocusRightId = settingsButton.id
        checkButton.nextFocusLeftId = addButton.id
        settingsButton.nextFocusRightId = addButton.id
        settingsButton.nextFocusLeftId = checkButton.id
        header.addView(addButton, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(checkButton, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(settingsButton, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)
        summary = TextView(this).apply {
            textSize = 15f; setTextColor(Color.LTGRAY); setPadding(0, 14, 0, 16)
        }
        root.addView(summary)
        val remoteRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        remoteStatus = TextView(this).apply {
            textSize = 13f; setTextColor(gold); setPadding(0, 0, 12, 0)
        }
        remoteRow.addView(remoteStatus, LinearLayout.LayoutParams(0, -2, 1f))
        qrImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = rounded(Color.WHITE, 10f)
            setPadding(6, 6, 6, 6)
            visibility = View.GONE
        }
        val qrSize = (100 * resources.displayMetrics.density).toInt()
        remoteRow.addView(qrImage, LinearLayout.LayoutParams(qrSize, qrSize))
        root.addView(remoteRow)
        updateRemoteStatus()
        scrollView = ScrollView(this).apply { isFocusable = false }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isFocusable = false }
        scrollView.addView(list)
        root.addView(scrollView, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(TextView(this).apply {
            text = getString(R.string.footer)
            textSize = 12f; setTextColor(Color.GRAY); setPadding(0, 12, 0, 0)
        })
        setContentView(root)
        render()
    }

    /**
     * DPAD is handled entirely here as a grid of rows of three buttons: the header row,
     * then CHECK / EDIT / DELETE for each playlist. This avoids relying on the TV
     * firmware's focus search, which on this box stays stuck on the header.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (navTargets.isEmpty()) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (activeDialog?.isShowing != true) {
                val row = navIndex / 3
                val col = navIndex % 3
                val rows = (navTargets.size + 2) / 3
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        navIndex = row * 3 + (col + 2) % 3
                        highlightNav(); return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        navIndex = row * 3 + (col + 1) % 3
                        highlightNav(); return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (row > 0) navIndex = (row - 1) * 3 + col
                        highlightNav(); return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (row + 1 < rows) {
                            navIndex = minOf((row + 1) * 3 + col, navTargets.lastIndex)
                            highlightNav()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        navTargets[navIndex].performClick()
                        return true
                    }
                    KeyEvent.KEYCODE_MENU -> { showSettings(); return true }
                    KeyEvent.KEYCODE_1 -> { navIndex = 0; highlightNav(); showAddDialog(); return true }
                    KeyEvent.KEYCODE_2 -> { navIndex = 1; highlightNav(); checkAll(); return true }
                    KeyEvent.KEYCODE_3 -> { navIndex = 2; highlightNav(); showSettings(); return true }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun highlightNav() {
        navTargets.forEachIndexed { index, b ->
            if (index == navIndex) {
                b.background = rounded(gold)
                b.setTextColor(Color.rgb(9, 9, 9))
            } else {
                b.background = rounded(Color.rgb(45, 38, 24))
                b.setTextColor(gold)
            }
        }
        val target = navTargets.getOrNull(navIndex)
        target?.requestFocus()
        if (target != null) target.post { ensureVisible(target) }
    }

    /** Keep the highlighted playlist button inside the scrollable list. */
    private fun ensureVisible(view: View) {
        if (!::scrollView.isInitialized || !view.isAttachedToWindow) return
        val viewPos = IntArray(2)
        val scrollPos = IntArray(2)
        view.getLocationOnScreen(viewPos)
        scrollView.getLocationOnScreen(scrollPos)
        val top = viewPos[1] - scrollPos[1]
        val bottom = top + view.height
        when {
            top < 8 -> scrollView.scrollBy(0, top - 16)
            bottom > scrollView.height - 8 -> scrollView.scrollBy(0, bottom - scrollView.height + 16)
        }
    }

    private fun rounded(color: Int, radiusDp: Float = 12f): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * resources.displayMetrics.density
        setColor(color)
    }

    private fun button(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label; isAllCaps = false; textSize = 14f; setTextColor(gold)
        background = rounded(Color.rgb(45, 38, 24))
        isFocusable = true; isFocusableInTouchMode = true
        setOnClickListener { action() }
        setPadding(16, 8, 16, 8)
    }

    private fun field(hintText: String, secret: Boolean = false): EditText = EditText(this).apply {
        hint = hintText; textSize = 17f; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        setSingleLine(true); setPadding(16, 8, 16, 8); background = rounded(Color.rgb(42, 42, 42), 8f)
        if (secret) inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun allowHttp(): Boolean =
        getSharedPreferences("xem_settings", MODE_PRIVATE).getBoolean("allow_http", false)

    private fun showAddDialog(existing: Playlist? = null) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 0) }
        val name = field(getString(R.string.hint_name))
        val server = field(getString(R.string.hint_server))
        val user = field(getString(R.string.hint_username))
        val pass = field(getString(R.string.hint_password), true)
        listOf(name, server, user, pass).forEach {
            box.addView(it, LinearLayout.LayoutParams(-1, 58).apply { bottomMargin = 10 })
        }
        existing?.let { name.setText(it.name); server.setText(it.server); user.setText(it.username); pass.setText(it.password) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(if (existing == null) R.string.dialog_add_title else R.string.dialog_edit_title))
            .setView(box).setNegativeButton(getString(R.string.button_cancel), null)
            .setPositiveButton(getString(if (existing == null) R.string.button_add else R.string.button_save), null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = name.text.toString().trim()
                val s = server.text.toString().trim()
                val u = user.text.toString().trim()
                val pw = pass.text.toString()
                if (n.isBlank() || s.isBlank() || u.isBlank() || pw.isBlank()) {
                    Toast.makeText(this, getString(R.string.error_complete_fields), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (s.startsWith("http://", ignoreCase = true) && !allowHttp()) {
                    Toast.makeText(this, getString(R.string.error_http_disabled_hint), Toast.LENGTH_LONG).show()
                }
                if (existing == null) items.add(Playlist(UUID.randomUUID().toString(), n, s, u, pw))
                else {
                    existing.name = n; existing.server = s; existing.username = u; existing.password = pw
                    existing.status = getString(R.string.status_not_checked); existing.expiry = null
                }
                persist(); render(); dialog.dismiss()
            }
        }
        dialog.show()
        dialog.window?.setBackgroundDrawable(rounded(Color.rgb(28, 28, 28), 20f))
        activeDialog = dialog
        dialog.setOnDismissListener { if (activeDialog == dialog) activeDialog = null }
    }

    private fun checkAll() {
        if (items.isEmpty()) {
            Toast.makeText(this, getString(R.string.toast_add_first), Toast.LENGTH_SHORT).show(); return
        }
        val snapshot = items.toList()
        snapshot.forEach { it.status = getString(R.string.status_checking) }
        render()
        val http = allowHttp()
        worker.execute {
            snapshot.forEach { p ->
                checkAndRefresh(p, http)
            }
        }
    }

    private fun checkOne(p: Playlist) {
        p.status = getString(R.string.status_checking); render()
        val http = allowHttp()
        worker.execute { checkAndRefresh(p, http) }
    }

    private fun checkAndRefresh(p: Playlist, http: Boolean) {
        try {
            XtreamChecker.check(applicationContext, p, http)
        } catch (e: Exception) {
            p.status = getString(R.string.error_check_failed, e.message ?: getString(R.string.error_unknown))
            p.lastChecked = System.currentTimeMillis() / 1000
        }
        runOnUiThread { persist(); render() }
    }

    private fun showSettings() {
        val prefs = getSharedPreferences("xem_settings", MODE_PRIVATE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(24, 12, 24, 0)
        }
        val daily = CheckBox(this).apply {
            text = getString(R.string.settings_daily)
            textSize = 17f; setTextColor(Color.WHITE); isChecked = prefs.getBoolean("daily_checks", true)
        }
        val notifications = CheckBox(this).apply {
            text = getString(R.string.settings_notifications)
            textSize = 17f; setTextColor(Color.WHITE); isChecked = prefs.getBoolean("notifications_enabled", true)
        }
        val http = CheckBox(this).apply {
            text = getString(R.string.settings_allow_http)
            textSize = 17f; setTextColor(Color.WHITE); isChecked = prefs.getBoolean("allow_http", false)
        }
        val remote = CheckBox(this).apply {
            text = getString(R.string.settings_remote)
            textSize = 17f; setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean("remote_input_enabled", false)
        }
        box.addView(daily); box.addView(notifications); box.addView(http); box.addView(remote)
        val dialog = AlertDialog.Builder(this).setTitle(getString(R.string.settings_title)).setView(box)
            .setNegativeButton(getString(R.string.button_cancel), null)
            .setPositiveButton(getString(R.string.button_save)) { _, _ ->
                prefs.edit()
                    .putBoolean("daily_checks", daily.isChecked)
                    .putBoolean("notifications_enabled", notifications.isChecked)
                    .putBoolean("allow_http", http.isChecked)
                    .putBoolean("remote_input_enabled", remote.isChecked)
                    .apply()
                scheduleDailyChecks()
                if (remote.isChecked) startRemote() else stopRemote()
                Toast.makeText(this, getString(R.string.toast_settings_saved), Toast.LENGTH_SHORT).show()
            }.create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(rounded(Color.rgb(28, 28, 28), 20f))
        activeDialog = dialog
        dialog.setOnDismissListener { if (activeDialog == dialog) activeDialog = null }
    }

    private fun scheduleDailyChecks() {
        val wm = WorkManager.getInstance(this)
        val prefs = getSharedPreferences("xem_settings", MODE_PRIVATE)
        if (!prefs.getBoolean("daily_checks", true)) {
            wm.cancelUniqueWork("xem_daily_expiry_check")
            return
        }
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = PeriodicWorkRequestBuilder<ExpiryWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(
            "xem_daily_expiry_check",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    "xem_expiry_alerts",
                    getString(R.string.notification_channel),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 501)
        }
    }

    private fun render() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        val now = System.currentTimeMillis() / 1000
        val active = items.count { it.expiry?.let { exp -> exp > now } == true }
        val expired = items.count { it.expiry?.let { exp -> exp <= now } == true }
        summary.text = getString(R.string.summary, items.size, active, expired)
        if (items.isEmpty()) {
            list.addView(TextView(this).apply {
                text = getString(R.string.empty_state)
                textSize = 20f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER; setPadding(20, 60, 20, 60)
            })
        }
        val cardButtons = mutableListOf<Button>()
        items.sortedBy { it.expiry ?: Long.MAX_VALUE }.forEach { p ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(18, 12, 18, 12); background = rounded(panel, 16f)
            }
            val badgeWidth = (96 * resources.displayMetrics.density).toInt()
            val badgeHeight = (54 * resources.displayMetrics.density).toInt()
            card.addView(ImageView(this).apply {
                setImageResource(R.drawable.xem_logo)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(badgeWidth, badgeHeight).apply { rightMargin = 14 })
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            details.addView(TextView(this).apply {
                text = p.name; textSize = 21f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            })
            val expiryText = if (p.expiry == null) getString(R.string.expiry_status, p.status) else {
                val date = SimpleDateFormat(getString(R.string.date_format), Locale.UK).format(Date(p.expiry!! * 1000))
                val days = p.daysRemaining() ?: 0
                val remaining = if (days < 0) getString(R.string.expired_label)
                                else getString(R.string.days_remaining, days)
                getString(R.string.expires_line, date, remaining)
            }
            details.addView(TextView(this).apply {
                text = expiryText; textSize = 17f; setTextColor(statusColor(p))
            })
            val checked = p.lastChecked?.let {
                getString(R.string.checked_suffix,
                    SimpleDateFormat(getString(R.string.date_time_format), Locale.UK).format(Date(it * 1000)))
            } ?: ""
            details.addView(TextView(this).apply {
                text = getString(R.string.status_line, p.status, p.activeConnections, p.maxConnections) + checked
                textSize = 12f; setTextColor(Color.LTGRAY)
            })
            val checkButton = button(getString(R.string.button_check)) { checkOne(p) }
            val editButton = button(getString(R.string.button_edit)) { showAddDialog(p) }
            val deleteButton = button(getString(R.string.button_delete)) { confirmDelete(p) }
            listOf(checkButton, editButton, deleteButton).forEach { it.id = View.generateViewId() }
            checkButton.nextFocusRightId = editButton.id
            checkButton.nextFocusLeftId = deleteButton.id
            editButton.nextFocusRightId = deleteButton.id
            editButton.nextFocusLeftId = checkButton.id
            deleteButton.nextFocusRightId = checkButton.id
            deleteButton.nextFocusLeftId = editButton.id
            cardButtons.addAll(listOf(checkButton, editButton, deleteButton))
            card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(checkButton)
            card.addView(editButton)
            card.addView(deleteButton)
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })
        }
        navTargets = headerActions + cardButtons
        if (navIndex >= navTargets.size) navIndex = 0
        highlightNav()
    }

    private fun statusColor(p: Playlist): Int {
        val days = p.daysRemaining()
        return when {
            p.expiry == null -> gold
            days!! < 0 -> Color.rgb(235, 85, 75)
            days < 7 -> Color.rgb(235, 85, 75)
            days < 30 -> Color.rgb(235, 175, 65)
            else -> Color.rgb(110, 195, 125)
        }
    }

    private fun confirmDelete(p: Playlist) {
        val dialog = AlertDialog.Builder(this).setTitle(getString(R.string.confirm_delete_title, p.name))
            .setMessage(getString(R.string.confirm_delete_message))
            .setNegativeButton(getString(R.string.button_cancel), null)
            .setPositiveButton(getString(R.string.button_delete)) { _, _ ->
                items.remove(p); persist(); render()
            }.create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(rounded(Color.rgb(28, 28, 28), 20f))
        activeDialog = dialog
        dialog.setOnDismissListener { if (activeDialog == dialog) activeDialog = null }
    }

    private fun persist() {
        try {
            store.save(items)
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.error_save_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    private fun startRemote() {
        if (remoteServer?.isRunning() == true) return
        val prefs = getSharedPreferences("xem_settings", MODE_PRIVATE)
        var pin = prefs.getString("remote_pin", null)
        if (pin.isNullOrBlank()) {
            pin = (100000..999999).random().toString()
            prefs.edit().putString("remote_pin", pin).apply()
        }
        val logoBytes = try { assets.open("xem_logo.png").use { it.readBytes() } } catch (_: Exception) { ByteArray(0) }
        val server = RemoteInputServer(REMOTE_PORT, pin, logoBytes) { p ->
            runOnUiThread {
                items.add(p)
                persist(); render()
                Toast.makeText(this, getString(R.string.remote_added, p.name), Toast.LENGTH_SHORT).show()
            }
        }
        if (server.start()) remoteServer = server
        else Toast.makeText(this, getString(R.string.remote_start_failed), Toast.LENGTH_LONG).show()
        updateRemoteStatus()
    }

    private fun stopRemote() {
        remoteServer?.stop()
        remoteServer = null
        updateRemoteStatus()
    }

    private fun updateRemoteStatus() {
        if (!::remoteStatus.isInitialized) return
        val server = remoteServer
        remoteStatus.text = if (server != null && server.isRunning()) {
            val pin = getSharedPreferences("xem_settings", MODE_PRIVATE).getString("remote_pin", "")
            val ip = RemoteInputServer.lanAddress(this)
            val url = "http://$ip:$REMOTE_PORT/?pin=$pin"
            qrImage.setImageBitmap(QrCode.encode(url))
            qrImage.visibility = if (qrImage.drawable != null) View.VISIBLE else View.GONE
            getString(R.string.remote_status, ip, REMOTE_PORT, pin)
        } else {
            qrImage.visibility = View.GONE
            getString(R.string.remote_off)
        }
    }

    override fun onDestroy() {
        remoteServer?.stop()
        super.onDestroy()
        worker.shutdown()
    }

    companion object {
        private const val REMOTE_PORT = 8088
    }
}
