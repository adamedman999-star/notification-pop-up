package com.tim.onenotify

import android.app.Activity
import android.app.Notification
import android.content.ComponentName
import android.content.Intent
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private var status: TextView? = null
    private val tick = object : Runnable {
        override fun run() {
            val s = if (NotifyService.instance != null) "подключён" else "НЕ подключён"
            status?.text = "Сервис: $s\nПолучено: ${NotifyService.count}\n${NotifyService.log}"
            h.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "OneNotify\n\n1. Дай доступ к уведомлениям\n2. Разреши показ поверх других окон\n3. Нажми «Тест»"
            textSize = 16f
        })
        fun btn(label: String, action: () -> Unit) = root.addView(Button(this).apply {
            text = label
            setOnClickListener { action() }
        })
        btn("Доступ к уведомлениям") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        btn("Показ поверх других окон") {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
        btn("Тест") { NotifyService.instance?.demo() }
        status = TextView(this).apply { textSize = 14f; setPadding(0, pad, 0, 0) }
        root.addView(status)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        h.post(tick)
    }

    override fun onPause() {
        h.removeCallbacks(tick)
        super.onPause()
    }
}

class NotifyService : NotificationListenerService() {

    companion object {
        var instance: NotifyService? = null
        var count = 0
        var log = "ещё ничего не приходило"
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var current: View? = null
    private val autoHide = Runnable { dismiss() }
    private val lastShown = HashMap<String, Long>()
    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        instance = null
        try {
            requestRebind(ComponentName(this, NotifyService::class.java))
        } catch (e: Exception) {
        }
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification
        val pkg = sbn.packageName
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        count++
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) {
            log = "#$count $pkg: пропущено (сводка группы)"
            return
        }

        val ex = n.extras
        val keys = ex.keySet().joinToString(", ")
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) {
            log = "#$count $pkg: пропущено (пустой текст)"
            return
        }
        val fp = "$pkg|$title|$text|${n.`when`}"
val now = System.currentTimeMillis()
lastShown.entries.removeAll { now - it.value > 24 * 60 * 60 * 1000 }
if (lastShown.containsKey(fp)) {
    log = "#$count $pkg: пропущено (уже показывали)"
    return
}
lastShown[fp] = now
log = "#$count $pkg: показываю\nКлючи extras: $keys"

        handler.post {
            val appIcon = try {
                packageManager.getApplicationIcon(pkg)
            } catch (e: Exception) {
                null
            }
            val avatar = try {
                n.getLargeIcon()?.loadDrawable(this
