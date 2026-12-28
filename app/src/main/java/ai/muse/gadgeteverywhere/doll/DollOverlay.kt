package ai.muse.gadgeteverywhere.doll

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import ai.muse.gadgeteverywhere.AppSettings
import ai.muse.gadgeteverywhere.ControlActivity
import kotlin.math.abs

/**
 * The FloatLayer robot as a floating companion (fork addition, phase 1):
 * draggable, tap to pet and open the app, idle animation from RobotView.
 * Off by default; the settings switch turns it on, and it needs the same
 * overlay grant cards use. Animation pauses while the screen is off.
 */
object DollOverlay {
    const val KEY = "doll_enabled"

    private val main = Handler(Looper.getMainLooper())
    private var container: FrameLayout? = null
    private var robot: RobotView? = null
    private var bubble: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var receiver: BroadcastReceiver? = null
    private val hideBubble = Runnable { bubble?.visibility = View.GONE }

    fun enabled(context: Context): Boolean = AppSettings.read(context).optBoolean(KEY, false)

    /** Show or hide to match the setting; safe to call from any thread. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        main.post { if (enabled(app) && Settings.canDrawOverlays(app)) show(app) else hide(app) }
    }

    fun hide(context: Context) {
        val app = context.applicationContext
        main.post {
            container?.let { view ->
                try { (app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view) } catch (_: Exception) { }
            }
            receiver?.let { try { app.unregisterReceiver(it) } catch (_: Exception) { } }
            receiver = null
            container = null
            robot = null
            bubble = null
            params = null
        }
    }

    private fun show(app: Context) {
        if (container != null) return
        val density = app.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val robotView = RobotView(app)
        val bubbleView = TextView(app).apply {
            visibility = View.GONE
            setTextColor(Color.rgb(0x1B, 0x24, 0x33))
            textSize = 13f
            maxLines = 3
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        }
        val frame = FrameLayout(app).apply {
            addView(bubbleView)
            addView(robotView, FrameLayout.LayoutParams(dp(132), dp(132), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }
        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE
        val layout = WindowManager.LayoutParams(
            dp(168), dp(196), type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(160)
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var downAt = 0L
        frame.setOnTouchListener { view, event ->
            val window = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = layout.x; startY = layout.y
                    downAt = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    layout.x = startX + (event.rawX - downX).toInt()
                    layout.y = startY + (event.rawY - downY).toInt()
                    try { window.updateViewLayout(view, layout) } catch (_: Exception) { }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.rawX - downX) + abs(event.rawY - downY)
                    if (moved < dp(12) && System.currentTimeMillis() - downAt < 400) {
                        robotView.pet()
                        app.startActivity(Intent(app, ControlActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    true
                }
                else -> false
            }
        }
        try {
            (app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(frame, layout)
        } catch (_: Exception) {
            return
        }
        container = frame
        robot = robotView
        bubble = bubbleView
        params = layout
        val screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                robotView.setPaused(intent?.action == Intent.ACTION_SCREEN_OFF)
            }
        }
        app.registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        })
        receiver = screenReceiver
    }

    private fun say(text: String, speaking: Boolean) {
        val clean = text.trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty()) return
        main.post {
            val view = bubble ?: return@post
            view.text = if (clean.length > 90) clean.take(90) + "…" else clean
            view.visibility = View.VISIBLE
            main.removeCallbacks(hideBubble)
            main.postDelayed(hideBubble, 6_000)
            if (speaking) robot?.say(clean) else robot?.wave()
        }
    }

    /** A card was shown: bubble its title, or a short slice of its text. */
    fun card(title: String, text: String) = say(title.ifBlank { text }, speaking = false)

    /** speech.say is speaking: bubble the words and move the mouth. */
    fun speech(text: String) = say(text, speaking = true)

    /** An alarm started ringing: startle awake. */
    fun alarm() = main.post { robot?.wakeUp() }
}
