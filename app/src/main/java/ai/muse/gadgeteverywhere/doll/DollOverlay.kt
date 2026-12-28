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
import ai.muse.gadgeteverywhere.DisplayActivity
import org.json.JSONObject
import kotlin.math.abs

/**
 * The FloatLayer robot as a floating companion (fork addition, phase 1):
 * draggable, tap to pet and open the app, idle animation from RobotView.
 * Off by default; the settings switch turns it on, and it needs the same
 * overlay grant cards use. Animation pauses while the screen is off.
 */
object DollOverlay {
    const val KEY = "doll_enabled"
    /**
     * Which character shows: "dog3d" (default, fork.8), "dog2d" (fork.7
     * artwork) or "robot". A stored legacy "dog" (the fork.7 default) and
     * a missing value both mean the 3D puppy.
     */
    const val CHARACTER_KEY = "doll_character"
    const val CHARACTER_DOG3D = "dog3d"
    const val CHARACTER_DOG = "dog2d"
    const val CHARACTER_ROBOT = "robot"

    fun character(context: Context): String =
        when (AppSettings.read(context).optString(CHARACTER_KEY, CHARACTER_DOG3D)) {
            CHARACTER_ROBOT -> CHARACTER_ROBOT
            CHARACTER_DOG -> CHARACTER_DOG
            else -> CHARACTER_DOG3D
        }

    private val main = Handler(Looper.getMainLooper())
    private var container: FrameLayout? = null
    private var slot: FrameLayout? = null
    private var robot: RobotView? = null
    private var dog3d: Dog3DView? = null
    /** 3D load failed once: stay on the 2D puppy until re-picked in settings. */
    private var fellBack = false
    private var lastCharacter: String? = null
    private var bubble: TextView? = null
    private var bubbleClose: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var receiver: BroadcastReceiver? = null
    private var appContext: Context? = null
    /** The latest bubble-mode card, kept so a tap can open the full card. */
    @Volatile private var lastCard: JSONObject? = null
    @Volatile private var lastCardUntil = 0L
    private val hideBubble = Runnable {
        bubble?.visibility = View.GONE
        bubbleClose?.visibility = View.GONE
        resize(large = false)
    }

    /** The bubble's × was tapped: hide now, keep the card for a robot tap. */
    private fun dismissBubble() {
        main.removeCallbacks(hideBubble)
        hideBubble.run()
    }

    fun enabled(context: Context): Boolean = AppSettings.read(context).optBoolean(KEY, false)

    /**
     * Bubble mode (fork.4): while the companion is on and can draw overlays,
     * cards show only in its bubble, never as the full card screen.
     */
    fun bubbleMode(context: Context): Boolean = enabled(context) && Settings.canDrawOverlays(context)

    /** Grow for a card bubble, shrink back for the idle companion. Main thread only. */
    private fun resize(large: Boolean) {
        val app = appContext ?: return
        val view = container ?: return
        val layout = params ?: return
        val density = app.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val width = if (large) minOf(dp(340), app.resources.displayMetrics.widthPixels - dp(24)) else dp(168)
        val height = if (large) dp(400) else dp(196)
        if (layout.width == width && layout.height == height) return
        layout.width = width
        layout.height = height
        layout.x = layout.x.coerceIn(0, maxOf(0, app.resources.displayMetrics.widthPixels - width))
        try { (app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).updateViewLayout(view, layout) } catch (_: Exception) { }
    }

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
            main.removeCallbacks(readyTimeout)
            dog3d?.destroyView()
            dog3d = null
            container = null
            slot = null
            robot = null
            bubble = null
            bubbleClose = null
            params = null
        }
    }

    /** 3D page never reported ready: fall back to the 2D puppy, visibly. */
    private val readyTimeout = Runnable {
        if (dog3d?.isReady != true) onDog3dError("載入逾時")
    }

    private fun onDog3dError(message: String) {
        if (fellBack) return
        fellBack = true
        main.removeCallbacks(readyTimeout)
        appContext?.let { applyCharacter(it) }
        largeBubble("3D 小狗載入失敗，已切換 2D 小狗：$message", 30_000)
    }

    /**
     * Show the picked character in the slot; main thread only. The 3D
     * WebView is created lazily on first use and kept for later switches.
     */
    private fun applyCharacter(app: Context) {
        val character = character(app)
        if (character == CHARACTER_DOG3D && lastCharacter != null && lastCharacter != CHARACTER_DOG3D) {
            fellBack = false // re-picked in settings: retry the 3D load
        }
        lastCharacter = character
        val use3d = character == CHARACTER_DOG3D && !fellBack
        if (use3d) {
            if (dog3d == null) {
                dog3d = Dog3DView(app).apply {
                    setErrorListener { message -> main.post { onDog3dError(message) } }
                }
                slot?.addView(dog3d, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            dog3d?.visibility = View.VISIBLE
            robot?.visibility = View.GONE
            if (dog3d?.isReady != true) {
                main.removeCallbacks(readyTimeout)
                main.postDelayed(readyTimeout, 15_000)
            }
        } else {
            main.removeCallbacks(readyTimeout)
            dog3d?.visibility = View.GONE
            dog3d?.setPaused(true)
            robot?.visibility = View.VISIBLE
            robot?.setCharacter(if (character == CHARACTER_ROBOT) CHARACTER_ROBOT else CHARACTER_DOG)
        }
    }

    private fun dog3dActive(): Boolean = dog3d?.visibility == View.VISIBLE && !fellBack

    // Action dispatch: the 3D puppy when it is showing, else the 2D view.
    private fun waveActive() { if (dog3dActive()) dog3d?.wave() else robot?.wave() }
    private fun sayActive(text: String) { if (dog3dActive()) dog3d?.say(text) else robot?.say(text) }

    private fun show(app: Context) {
        appContext = app
        if (container != null) {
            // Already floating: a character switch applies in place.
            applyCharacter(app)
            return
        }
        val density = app.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val robotView = RobotView(app)
        val bubbleView = TextView(app).apply {
            visibility = View.GONE
            setTextColor(Color.rgb(0x1B, 0x24, 0x33))
            textSize = 13f
            maxLines = 12
            ellipsize = android.text.TextUtils.TruncateAt.END
            // Right padding leaves room for the × so it never covers text.
            setPadding(dp(10), dp(6), dp(42), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        }
        // A 40dp touch target with a small × glyph; as a clickable child it
        // consumes its own taps, so dismissing never pets or drags the robot.
        val closeView = TextView(app).apply {
            visibility = View.GONE
            this.text = "×"
            contentDescription = "Close bubble"
            setTextColor(Color.rgb(0x5A, 0x67, 0x7D))
            textSize = 18f
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END)
            setOnClickListener { dismissBubble() }
        }
        // The character slot: 2D artwork view, with the 3D WebView added
        // over it when the 3D puppy is picked (fork.8).
        val slotView = FrameLayout(app).apply {
            addView(robotView, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        val frame = FrameLayout(app).apply {
            addView(bubbleView)
            addView(closeView)
            addView(slotView, FrameLayout.LayoutParams(dp(132), dp(132), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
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
                        if (dog3dActive()) dog3d?.pet() else robotView.pet()
                        // A tap is the person asking: show the full card behind
                        // the bubble while it is fresh; else ask Muse when a
                        // doll Worker is configured (fork.6); else open the app.
                        val card = lastCard?.takeIf { System.currentTimeMillis() < lastCardUntil }
                        when {
                            card != null -> app.startActivity(Intent(app, DisplayActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                .putExtra("request", JSONObject(card.toString()).put("mode", "card").toString()))
                            DollAsk.configured(app) -> app.startActivity(
                                Intent(app, AskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                            else -> app.startActivity(
                                Intent(app, ControlActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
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
        slot = slotView
        robot = robotView
        bubble = bubbleView
        bubbleClose = closeView
        params = layout
        applyCharacter(app)
        val screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val off = intent?.action == Intent.ACTION_SCREEN_OFF
                robotView.setPaused(off)
                // Rendering pauses with the screen off, resumes on (fork.8).
                if (dog3dActive()) dog3d?.setPaused(off)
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
            resize(large = false)
            view.maxLines = 3
            view.text = if (clean.length > 90) clean.take(90) + "…" else clean
            view.visibility = View.VISIBLE
            bubbleClose?.visibility = View.VISIBLE
            main.removeCallbacks(hideBubble)
            main.postDelayed(hideBubble, 6_000)
            if (speaking) sayActive(clean) else waveActive()
        }
    }

    /** A card was shown: bubble its title, or a short slice of its text. */
    fun card(title: String, text: String) = say(title.ifBlank { text }, speaking = false)

    /**
     * Bubble mode: the card itself is the bubble — title in full, then the
     * text (multi-line, truncated past 800 chars; buttons and images are not
     * shown). Stays for [durationMs]; the request is kept for a tap.
     */
    fun cardBubble(context: Context, request: JSONObject, durationMs: Long) {
        val app = context.applicationContext
        lastCard = JSONObject(request.toString())
        lastCardUntil = System.currentTimeMillis() + maxOf(durationMs, 300_000)
        refresh(app)
        val title = request.optString("title").trim()
        val text = request.optString("text").trim()
        val body = when {
            title.isEmpty() -> text
            text.isEmpty() -> title
            else -> "$title\n$text"
        }
        main.post {
            val view = bubble ?: return@post
            resize(large = true)
            view.maxLines = 12
            view.text = if (body.length > 800) body.take(800) + "…" else body
            view.visibility = View.VISIBLE
            bubbleClose?.visibility = View.VISIBLE
            main.removeCallbacks(hideBubble)
            main.postDelayed(hideBubble, durationMs)
            waveActive()
        }
    }

    /** screen.clear in bubble mode: drop the bubble and the kept card. */
    fun clearBubble() {
        lastCard = null
        lastCardUntil = 0
        main.post {
            main.removeCallbacks(hideBubble)
            bubble?.visibility = View.GONE
            bubbleClose?.visibility = View.GONE
            resize(large = false)
        }
    }

    /** speech.say is speaking: bubble the words and move the mouth. */
    fun speech(text: String) = say(text, speaking = true)

    /** A large bubble that stays for [durationMs]; shared by ask states. */
    private fun largeBubble(text: String, durationMs: Long) {
        main.post {
            val view = bubble ?: return@post
            resize(large = true)
            view.maxLines = 12
            view.text = if (text.length > 800) text.take(800) + "…" else text
            view.visibility = View.VISIBLE
            bubbleClose?.visibility = View.VISIBLE
            main.removeCallbacks(hideBubble)
            main.postDelayed(hideBubble, durationMs)
        }
    }

    /** Ask Muse (fork.6): the question is out, show the thinking state. */
    fun askStarted(context: Context, question: String) {
        refresh(context.applicationContext)
        largeBubble("思考中…\n$question", 190_000)
        main.post { if (dog3dActive()) dog3d?.thinking() else robot?.thinking() }
    }

    /**
     * The answer is back: large bubble (truncated past 800 chars), kept as
     * the fresh card so tapping the robot opens the full text. Read aloud
     * when the doll TTS switch is on.
     */
    fun askAnswer(context: Context, answer: String) {
        val app = context.applicationContext
        lastCard = JSONObject().put("title", "Muse 回答").put("text", answer)
        lastCardUntil = System.currentTimeMillis() + 300_000
        refresh(app)
        largeBubble(answer, 120_000)
        main.post { sayActive(answer) }
        if (AppSettings.read(app).optBoolean(DollAsk.TTS_KEY, false)) speakAloud(app, answer)
    }

    /** Asking failed or timed out: bubble the reason. */
    fun askError(context: Context, message: String) {
        refresh(context.applicationContext)
        largeBubble("問 Muse 失敗：$message", 30_000)
        main.post { waveActive() }
    }

    private var tts: android.speech.tts.TextToSpeech? = null
    private var ttsPending: String? = null

    /** Optional answer read-aloud with the device TTS engine. */
    private fun speakAloud(app: Context, text: String) {
        val spoken = text.take(android.speech.tts.TextToSpeech.getMaxSpeechInputLength())
        main.post {
            val engine = tts
            if (engine == null) {
                ttsPending = spoken
                tts = android.speech.tts.TextToSpeech(app) { status ->
                    if (status == android.speech.tts.TextToSpeech.SUCCESS) {
                        tts?.language = java.util.Locale.TAIWAN
                        ttsPending?.let { tts?.speak(it, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "doll-answer") }
                    }
                    ttsPending = null
                }
            } else {
                engine.speak(spoken, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "doll-answer")
            }
        }
    }

    /** An alarm started ringing: startle awake. */
    fun alarm() = main.post { if (dog3dActive()) dog3d?.wakeUp() else robot?.wakeUp() }
}
