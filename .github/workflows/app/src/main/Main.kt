package com.tim.onenotify

import android.app.Activity
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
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
    // Своё уведомление о батарее: один раз при достижении 15%
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level < 0 || scale <= 0) return
            val percent = level * 100 / scale
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            val prefs = getSharedPreferences("battery", MODE_PRIVATE)

            // Поставили на зарядку или заряд выше порога: сбрасываем
            if (plugged || percent > 15) {
                prefs.edit().putBoolean("shown", false).apply()
                return
            }
            if (prefs.getBoolean("shown", false)) return
            if (!Settings.canDrawOverlays(this@NotifyService)) return

            prefs.edit().putBoolean("shown", true).apply()
            show("Низкий заряд батареи", "Осталось $percent%", null, ownIcon(), 0, null)
        }
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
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
        try {
            unregisterReceiver(batteryReceiver)
        } catch (e: Exception) {
        }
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
        // Системные уведомления о низком заряде пропускаем, показываем своё
        if (isSystemLowBattery(pkg, "$title $text")) {
            log = "#$count $pkg: пропущено (системное о батарее)"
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
                n.getLargeIcon()?.loadDrawable(this)
            } catch (e: Exception) {
                null
            }
            show(title, text, avatar, appIcon, mediaIcon(text)) {
                try {
                    n.contentIntent?.send()
                } catch (e: Exception) {
                }
            }
        }
    }

    private var demoStep = 0

    // Каждое нажатие «Тест» показывает следующий тип сообщения
    fun demo() {
        handler.post {
            val samples = listOf("📷 Фото", "🎤 Голосовое сообщение", "Видеосообщение")
            val sample = samples[demoStep++ % samples.size]
            show("OneNotify", sample, null, ownIcon(), mediaIcon(sample), null)
        }
    }

    private fun ownIcon(): Drawable? = try {
        packageManager.getApplicationIcon(packageName)
    } catch (e: Exception) {
        null
    }

    private fun isSystemLowBattery(pkg: String, content: String): Boolean {
        val system = pkg == "android" || pkg.startsWith("com.android.") ||
            pkg.startsWith("com.samsung.") || pkg.startsWith("com.sec.")
        if (!system || pkg.contains("messaging") || pkg.contains("mms")) return false
        val t = content.lowercase()
        val battery = listOf("батаре", "аккумулятор", "заряд", "battery").any { it in t }
        val low = listOf("низк", "разряж", "мало заряда", "low").any { it in t }
        // Samsung пишет «Battery power 13%» без слова low, поэтому ловим и проценты
        val percent = Regex("\\d+\\s*%").containsMatchIn(t)
        return battery && (low || percent)
    }

    // Возвращает иконку по типу сообщения или 0, если это обычный текст
    private fun mediaIcon(text: String): Int {
        val line = text.lines().lastOrNull { it.isNotBlank() } ?: return 0
        // Убираем «Имя: » в групповых чатах
        val body = line.substringAfter(": ").trim().lowercase()
        // Убираем эмодзи в начале
        val words = body.dropWhile { !it.isLetter() }
        fun starts(pattern: String) =
            Regex("^($pattern)(?![а-яёa-z])").containsMatchIn(words)

        return when {
            starts("видеосообщение|video message") -> R.drawable.ic_video
            body.startsWith("🎤") || starts("голосовое сообщение|voice message") ->
                R.drawable.ic_voice
            body.startsWith("📷") || body.startsWith("🖼") ||
                starts("фото|фотография|photo") -> R.drawable.ic_photo
            else -> 0
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun show(
        title: String,
        text: String,
        avatar: Drawable?,
        appIcon: Drawable?,
        badge: Int,
        onTap: (() -> Unit)?
    ) {
        if (!Settings.canDrawOverlays(this)) {
            log += " | нет разрешения поверх окон"
            return
        }
        removeNow()

        val fg = 0xFF111111.toInt()
        val fg2 = 0xFF555555.toInt()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = GradientDrawable().apply {
                setColor(0xFFFFFFFF.toInt())
                cornerRadius = dp(30).toFloat()
                setStroke(dp(1), 0x22000000)
            }
        }

        val photo = avatar ?: appIcon
        if (photo != null) {
            val box = FrameLayout(this)
            val photoView = ImageView(this).apply {
                setImageDrawable(photo)
                scaleType = ImageView.ScaleType.CENTER_CROP
                if (avatar != null) {
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setOval(0, 0, view.width, view.height)
                        }
                    }
                    clipToOutline = true
                }
            }
              box.addView(photoView, FrameLayout.LayoutParams(dp(40), dp(40)))
            if (avatar != null && appIcon != null) {
                box.addView(
                    ImageView(this).apply { setImageDrawable(appIcon) },
                    FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END)
                )
            }
         card.addView(box, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
        }

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (title.isNotBlank()) {
            col.addView(TextView(this).apply {
                this.text = title
                setTextColor(fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        if (text.isNotBlank()) {
            col.addView(TextView(this).apply {
                this.text = text
                setTextColor(fg2)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        card.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // Иконка типа сообщения справа
        if (badge != 0) {
            card.addView(
                ImageView(this).apply { setImageResource(badge) },
                LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginStart = dp(10) }
            )
        }

        val container = FrameLayout(this).apply {
            setPadding(dp(12), 0, dp(12), 0)
            addView(card, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }

        var downY = 0f
        container.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dy = e.rawY - downY
                    if (dy < -dp(20)) {
                        dismiss()
                    } else if (Math.abs(dy) < dp(10)) {
                        dismiss()
                        onTap?.invoke()
                    }
                    true
                }
                else -> true
            }
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
            y = dp(4)
        }

        try {
            wm.addView(container, lp)
        } catch (e: Exception) {
            log += " | ошибка окна: ${e.message}"
            return
        }
        current = container

        handler.postDelayed({
            if (current === container) {
                card.alpha = 1f
                card.scaleX = 1f
                col.alpha = 1f
            }
        }, 700)

        // Раскрытие в стороны от центра
        card.alpha = 0f
        card.scaleX = 0.3f
        col.alpha = 0f
        card.post {
            card.pivotX = card.width / 2f
            card.animate().scaleX(1f).alpha(1f).setDuration(260)
                .setInterpolator(DecelerateInterpolator()).start()
            col.animate().alpha(1f).setStartDelay(120).setDuration(180).start()
        }
        handler.removeCallbacks(autoHide)
        handler.postDelayed(autoHide, 5000)
    }

    private fun dismiss() {
        val v = current ?: return
        current = null
        handler.removeCallbacks(autoHide)
        val card = (v as FrameLayout).getChildAt(0)
        card.pivotX = card.width / 2f
        card.animate().scaleX(0.3f).alpha(0f).setDuration(200).withEndAction {
            try {
                wm.removeView(v)
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun removeNow() {
        val v = current ?: return
        current = null
        handler.removeCallbacks(autoHide)
        try {
            wm.removeView(v)
        } catch (e: Exception) {
        }
    }
}
