package com.shihab.gameshell

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.doOnLayout
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The Game Turbo style overlay: a small handle on the edge of the screen that
 * opens a card with live frame rate, memory, temperature, brightness, do-not-
 * disturb and the shell's own actions.
 *
 * Everything here runs without root. The card lives inside the activity's own
 * window, so it needs no SYSTEM_ALERT_WINDOW permission either.
 */
class GamePanel(
    private val act: Activity,
    private val parent: FrameLayout,
    private val actions: Actions,
) {

    interface Actions {
        fun onRotate()
        fun onReload()
        fun onHome()
    }

    private companion object {
        const val PREFS = "gameshell"
        const val KEY_ON = "panel_on"
        const val KEY_SIDE = "panel_side"
        const val KEY_Y = "panel_y"
        const val RAM_GB = 1024.0 * 1024 * 1024
    }

    private val prefs = act.getSharedPreferences(PREFS, Activity.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    private val accent = 0xFFFFC53D.toInt()
    private val ink = 0xFFE6E9EF.toInt()
    private val dim = 0xFF9AA4B2.toInt()
    private val cardColor = 0xFA12161F.toInt()

    private var bubble: View? = null
    private var panel: View? = null
    private var scrim: View? = null

    private var fpsText: TextView? = null
    private var kpiText: TextView? = null
    private var ramText: TextView? = null
    private var ramTrack: FrameLayout? = null
    private var ramFill: View? = null
    private var tempText: TextView? = null
    private var dndChip: TextView? = null
    private var spark: Sparkline? = null

    private val monitor = PerfMonitor { sample ->
        fpsText?.text = sample.fps.toString()
        kpiText?.text = String.format(
            Locale.US,
            "জ্যাঙ্ক %d%% · সর্বোচ্চ %d ms",
            sample.jank,
            sample.worstMs.roundToInt(),
        )
        spark?.push(sample.fps)
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateStats()
            main.postDelayed(this, 1000)
        }
    }

    // --------------------------------------------------------------- public

    fun attach() {
        scrim = View(act).apply {
            setBackgroundColor(0x66000000)
            visibility = View.GONE
            setOnClickListener { closePanel() }
        }
        parent.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))

        panel = buildPanel().also { it.visibility = View.GONE }
        parent.addView(panel, FrameLayout.LayoutParams(dp(296), WRAP))

        bubble = buildBubble()
        parent.addView(bubble, FrameLayout.LayoutParams(dp(46), dp(46)))

        parent.doOnLayout { restoreBubble() }
        setBubbleVisible(prefs.getBoolean(KEY_ON, true))
    }

    fun detach() {
        closePanel()
        monitor.stop()
        main.removeCallbacks(ticker)
        scrim?.let { parent.removeView(it) }
        panel?.let { parent.removeView(it) }
        bubble?.let { parent.removeView(it) }
    }

    fun setBubbleVisible(on: Boolean) {
        bubble?.visibility = if (on) View.VISIBLE else View.GONE
        if (!on) closePanel()
    }

    fun isBubbleVisible() = prefs.getBoolean(KEY_ON, true)

    /** Keeps the handle on screen after the window changed shape (rotation). */
    fun onWindowChanged() {
        val view = bubble ?: return
        if (parent.width == 0 || parent.height == 0) return
        view.y = view.y.coerceIn(0f, (parent.height - view.height).coerceAtLeast(0).toFloat())
        snapToEdge(view)
        closePanel()
    }

    fun toggleBubble(): Boolean {
        val on = !prefs.getBoolean(KEY_ON, true)
        prefs.edit().putBoolean(KEY_ON, on).apply()
        setBubbleVisible(on)
        return on
    }

    // ------------------------------------------------------------- the card

    private fun buildPanel(): View {
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(cardColor)
                setStroke(dp(1), 0x33FFFFFF)
            }
            setPadding(dp(16), dp(12), dp(16), dp(14))
            elevation = dp(10).toFloat()
        }

        val header = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            text("গেম টার্বো", 13f, accent, bold = true),
            LinearLayout.LayoutParams(0, WRAP, 1f),
        )
        header.addView(chip("✕") { closePanel() })
        card.addView(header)

        val fpsRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, dp(6), 0, 0)
        }
        fpsText = text("–", 34f, ink, bold = true).apply { letterSpacing = 0.02f }
        fpsRow.addView(fpsText)
        fpsRow.addView(
            text(" FPS", 13f, dim).apply { setPadding(0, 0, 0, dp(6)) },
        )
        kpiText = text("", 10f, dim).apply {
            gravity = Gravity.END
            setPadding(0, 0, 0, dp(8))
        }
        fpsRow.addView(kpiText, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
            gravity = Gravity.END
        })
        card.addView(fpsRow)

        spark = Sparkline(act, accent, dim).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(34))
        }
        card.addView(spark)

        card.addView(divider())

        ramText = text("–", 12f, ink)
        card.addView(row("RAM", ramText!!))
        val track = FrameLayout(act).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(3).toFloat()
                setColor(0x2EFFFFFF)
            }
        }
        ramFill = View(act).apply { setBackgroundColor(accent) }
        track.addView(ramFill, FrameLayout.LayoutParams(0, MATCH))
        ramTrack = track
        card.addView(
            track,
            LinearLayout.LayoutParams(MATCH, dp(5)).apply { bottomMargin = dp(10) },
        )

        tempText = text("–", 12f, ink)
        card.addView(row("তাপমাত্রা · ব্যাটারি", tempText!!))

        card.addView(divider())

        val brightLabel = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brightLabel.addView(text("উজ্জ্বলতা", 11f, dim), LinearLayout.LayoutParams(0, WRAP, 1f))
        card.addView(brightLabel)

        val seek = SeekBar(act).apply {
            max = 100
            progress = currentBrightness()
            splitTrack = false
            minHeight = dp(26)
            progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(0x5CFFFFFF)
            thumbTintList = ColorStateList.valueOf(accent)
            setPadding(0, dp(6), 0, dp(6))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser) applyBrightness(value)
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        card.addView(seek, LinearLayout.LayoutParams(MATCH, dp(30)))

        val tools = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(4))
        }
        tools.addView(tool("⇄", "ঘোরান") { actions.onRotate(); closePanel() })
        tools.addView(tool("⟳", "রিলোড") { actions.onReload(); closePanel() })
        tools.addView(tool("⌂", "হোম") { actions.onHome(); closePanel() })
        card.addView(tools)

        val foot = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        dndChip = chip("") { toggleDnd() }
        foot.addView(dndChip)
        foot.addView(
            chip("হ্যান্ডেল লুকাও") {
                prefs.edit().putBoolean(KEY_ON, false).apply()
                setBubbleVisible(false)
            }.apply { setPadding(dp(10), dp(7), dp(10), dp(7)) },
            LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(8) },
        )
        card.addView(foot)

        updateDndLabel()
        return card
    }

    private fun buildBubble(): View {
        val wrap = FrameLayout(act).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xD910141B.toInt())
                setStroke(dp(1), 0x99FFC53D.toInt())
            }
            elevation = dp(8).toFloat()
        }
        wrap.addView(
            text("◉", 17f, accent).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(MATCH, MATCH),
        )
        applyDrag(wrap)
        return wrap
    }

    private fun applyDrag(view: View) {
        var downX = 0f
        var downY = 0f
        var startX = 0f
        var startY = 0f
        var dragged = false

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = v.x
                    startY = v.y
                    dragged = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) dragged = true
                    val maxX = (parent.width - v.width).coerceAtLeast(0).toFloat()
                    val maxY = (parent.height - v.height).coerceAtLeast(0).toFloat()
                    v.x = (startX + dx).coerceIn(0f, maxX)
                    v.y = (startY + dy).coerceIn(0f, maxY)
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (dragged) {
                        snapToEdge(v)
                    } else {
                        togglePanel()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun snapToEdge(view: View) {
        val left = view.x + view.width / 2f < parent.width / 2f
        prefs.edit()
            .putInt(KEY_SIDE, if (left) 0 else 1)
            .putFloat(KEY_Y, view.y)
            .apply()
        view.animate()
            .x(if (left) dp(4).toFloat() else (parent.width - view.width - dp(4)).toFloat())
            .setDuration(160)
            .start()
    }

    private fun restoreBubble() {
        val view = bubble ?: return
        if (parent.width == 0 || parent.height == 0) return
        val maxX = (parent.width - view.width).coerceAtLeast(0).toFloat()
        val maxY = (parent.height - view.height).coerceAtLeast(0).toFloat()
        val y = prefs.getFloat(KEY_Y, -1f)
        view.y = if (y < 0f) parent.height * 0.32f else y.coerceIn(0f, maxY)
        view.x = if (prefs.getInt(KEY_SIDE, 1) == 0) dp(4).toFloat()
        else maxX - dp(4)
    }

    private fun togglePanel() {
        if (panel?.visibility == View.VISIBLE) closePanel() else openPanel()
    }

    private fun openPanel() {
        val card = panel ?: return
        val maxW = (parent.width - dp(24)).coerceAtLeast(dp(240))
        card.layoutParams = (card.layoutParams as FrameLayout.LayoutParams).apply {
            width = minOf(dp(296), maxW)
        }
        card.visibility = View.VISIBLE
        scrim?.visibility = View.VISIBLE
        card.alpha = 0f
        card.scaleX = 0.94f
        card.scaleY = 0.94f
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150).start()
        card.post { placePanel() }
        updateStats()
        updateDndLabel()
        monitor.start()
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    private fun closePanel() {
        panel?.visibility = View.GONE
        scrim?.visibility = View.GONE
        monitor.stop()
        main.removeCallbacks(ticker)
    }

    private fun placePanel() {
        val card = panel ?: return
        if (card.width == 0) return
        val margin = dp(12)
        val maxX = (parent.width - card.width - margin).coerceAtLeast(margin)
        val maxY = (parent.height - card.height - margin).coerceAtLeast(margin)

        val bubbleCenter = (bubble?.y ?: 0f) + (bubble?.height ?: 0) / 2f
        val nearRight = (bubble?.x ?: 0f) + (bubble?.width ?: 0) / 2f > parent.width / 2f
        val x = if (nearRight) maxX else margin
        val y = (bubbleCenter - card.height / 2f).coerceIn(margin.toFloat(), maxY.toFloat())

        card.x = x.toFloat()
        card.y = y.toFloat()
    }

    // ----------------------------------------------------------- live stats

    private fun updateStats() {
        val am = act.getSystemService(Activity.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)

        val used = (info.totalMem - info.availMem) / RAM_GB
        val total = info.totalMem / RAM_GB
        ramText?.text = String.format(Locale.US, "%.1f / %.1f GB", used, total)

        val fraction = ((info.totalMem - info.availMem).toDouble() / info.totalMem).toFloat()
        ramTrack?.let { track ->
            val fillWidth = (track.width * fraction.coerceIn(0f, 1f)).roundToInt()
            ramFill?.layoutParams = (ramFill?.layoutParams as FrameLayout.LayoutParams).apply {
                width = fillWidth
            }
            ramFill?.requestLayout()
        }

        val battery = act.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
        val scale = (battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100).coerceAtLeast(1)
        val percent = level * 100 / scale
        tempText?.text = String.format(Locale.US, "%.1f°C · %d%%", temp, percent)
    }

    // ------------------------------------------------------------- actions

    private fun currentBrightness(): Int {
        val attr = act.window.attributes.screenBrightness
        if (attr >= 0f) return (attr * 100).roundToInt()
        val system = Settings.System.getInt(
            act.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS,
            128,
        ).coerceAtLeast(1)
        return (system * 100 / 255).coerceIn(5, 100)
    }

    private fun applyBrightness(value: Int) {
        val attrs = act.window.attributes
        attrs.screenBrightness = if (value <= 0) -1f else max(0.05f, value / 100f)
        act.window.attributes = attrs
    }

    private fun toggleDnd() {
        val nm = act.getSystemService(NotificationManager::class.java) ?: return
        if (!nm.isNotificationPolicyAccessGranted) {
            act.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return
        }
        val silent = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_NONE
        nm.setInterruptionFilter(
            if (silent) NotificationManager.INTERRUPTION_FILTER_NONE
            else NotificationManager.INTERRUPTION_FILTER_ALL,
        )
        updateDndLabel()
    }

    private fun updateDndLabel() {
        val nm = act.getSystemService(NotificationManager::class.java)
        val granted = nm?.isNotificationPolicyAccessGranted == true
        val silent = granted && nm?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE
        dndChip?.text = when {
            !granted -> "নীরব মোড · অনুমতি দিন"
            silent -> "নীরব: চালু"
            else -> "নীরব: বন্ধ"
        }
        dndChip?.setTextColor(if (silent) accent else dim)
    }

    // --------------------------------------------------------------- pieces

    private fun row(label: String, value: TextView): View =
        LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(text(label, 11f, dim), LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(value)
        }

    private fun tool(glyph: String, label: String, onClick: () -> Unit): View =
        LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0x1AFFFFFF)
            }
            setPadding(0, dp(8), 0, dp(8))
            addView(text(glyph, 16f, ink).apply { gravity = Gravity.CENTER })
            addView(text(label, 10f, dim).apply { gravity = Gravity.CENTER })
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                leftMargin = dp(6)
                rightMargin = dp(6)
            }
        }

    private fun chip(label: String, onClick: () -> Unit): TextView =
        text(label, 11f, dim).apply {
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(0x1AFFFFFF)
            }
            setPadding(dp(10), dp(7), dp(10), dp(7))
            setOnClickListener { onClick() }
        }

    private fun divider(): View = View(act).apply {
        setBackgroundColor(0x1AFFFFFF)
        layoutParams = LinearLayout.LayoutParams(MATCH, dp(1)).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        }
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(act).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun dp(value: Int): Int =
        (value * act.resources.displayMetrics.density).toInt()

    private val MATCH get() = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP get() = ViewGroup.LayoutParams.WRAP_CONTENT

    /** A 60 sample trace of the frame rate, drawn without any dependency. */
    private class Sparkline(act: Activity, private val accent: Int, private val dim: Int) :
        View(act) {

        private val history = ArrayDeque<Int>()
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            color = accent
        }
        private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f
            color = dim
            alpha = 60
        }
        private val path = Path()

        fun push(fps: Int) {
            history.addLast(fps)
            while (history.size > 60) history.removeFirst()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val mid = h * 0.66f
            canvas.drawLine(0f, mid, w, mid, base)
            if (history.size < 2) return

            val peak = max(60, history.maxOrNull() ?: 60).toFloat()
            path.reset()
            history.forEachIndexed { index, fps ->
                val x = index * w / (history.size - 1).coerceAtLeast(1)
                val y = h - (fps / peak) * h
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, line)
        }
    }
}
