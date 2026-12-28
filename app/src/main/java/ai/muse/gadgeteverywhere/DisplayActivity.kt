package ai.muse.gadgeteverywhere

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import ai.muse.gadgeteverywhere.doll.RobotView
import androidx.media3.ui.PlayerView
import org.json.JSONObject

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DisplayActivity : Activity(), MuseScreen {
    companion object {
        /** A card of the app's own ([SelfTest]): it shows without the service, and Muse is not told of it. */
        const val EXTRA_LOCAL = "local"
    }

    private var panel: CardPanel? = null
    private var playerView: PlayerView? = null
    private var job = ""
    private val main = Handler(Looper.getMainLooper())
    private val bubbleTimeout = Runnable { finish() }

    override fun closeMuseScreen() = finish()

    override fun onCreate(state: Bundle?) { super.onCreate(state); render(intent) }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); render(intent) }

    private fun render(intent: Intent) {
        val local = intent.getBooleanExtra(EXTRA_LOCAL, false)
        val bridge = if (local) null else DeviceBridge.current ?: return finish()
        val request = try { JSONObject(intent.getStringExtra("request") ?: "{}") } catch (_: Exception) { return finish() }
        // What this window showed before is replaced, not hidden: nobody else has taken over.
        bridge?.museScreen?.clear()
        panel?.release()
        panel = null
        playerView?.player = null
        playerView = null
        job = request.optString("job_id")
        bridge?.museScreen = java.lang.ref.WeakReference(this)
        main.removeCallbacks(bubbleTimeout)
        // A card that asked to wake the screen shows over the lock screen, like an alarm; any other card resets both.
        // Bubble mode (fork.4) only arrives for wake cards: overlay windows
        // stay behind the lock screen, so the bubble rides this activity.
        val bubble = bridge != null && request.optString("mode") == "bubble"
        val wake = request.optBoolean("wake") || bubble
        if (Build.VERSION.SDK_INT >= 27) {
            setTurnScreenOn(wake)
            setShowWhenLocked(wake)
        } else if (wake) {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        } else {
            @Suppress("DEPRECATION")
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (bridge != null && request.optString("mode") == "media") {
            playerView = PlayerView(this).apply { player = bridge.media.player; useController = true }
            setContentView(playerView)
            bridge.screen = JSONObject().put("state", "rendered").put("mode", "media").put("job_id", job)
            return
        }
        if (bubble) {
            renderBubble(bridge!!, request)
            return
        }
        window.setBackgroundDrawableResource(R.color.bg)
        val card = CardPanel(this, request, this, local) { finish() }
        panel = card
        setContentView(card.root)
        card.open()
    }

    /** Bubble-only wake screen: the robot and its speech bubble, no card. Tap closes. */
    private fun renderBubble(bridge: DeviceBridge, request: JSONObject) {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val title = request.optString("title").trim()
        val text = request.optString("text").trim()
        val body = when {
            title.isEmpty() -> text
            text.isEmpty() -> title
            else -> "$title\n$text"
        }
        val bubble = TextView(this).apply {
            setTextColor(Color.rgb(0x1B, 0x24, 0x33))
            textSize = 15f
            maxLines = 14
            ellipsize = android.text.TextUtils.TruncateAt.END
            // Right padding leaves room for the × so it never covers text.
            setPadding(dp(14), dp(10), dp(50), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(16).toFloat()
            }
            this.text = if (body.length > 800) body.take(800) + "…" else body
        }
        // Lock-screen bubble screen stays on the 2D artwork (fork.8): it
        // must appear instantly over the keyguard, with no WebView/GLB load.
        val robot = RobotView(this)
        // Explicit × on the bubble's top corner; tapping anywhere else
        // still closes too.
        val close = TextView(this).apply {
            this.text = "×"
            contentDescription = "Close bubble"
            setTextColor(Color.rgb(0x5A, 0x67, 0x7D))
            textSize = 20f
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener { finish() }
        }
        val bubbleWrap = FrameLayout(this).apply {
            addView(bubble, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            ))
            addView(close, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END))
        }
        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(0xB3, 0x10, 0x14, 0x1C))
            addView(bubbleWrap, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply { setMargins(dp(20), 0, dp(20), dp(190)) })
            addView(robot, FrameLayout.LayoutParams(dp(160), dp(160), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                .apply { bottomMargin = dp(24) })
            setOnClickListener { finish() }
        }
        setContentView(frame)
        robot.wave()
        bridge.screen = JSONObject().put("state", "rendered").put("mode", "bubble").put("job_id", job)
            .put("title", title).put("text", text)
        bridge.emit("screen.shown", JSONObject().put("job_id", job))
        main.postDelayed(bubbleTimeout, request.optLong("bubble_ms", 30_000).coerceIn(5_000, 300_000))
    }

    override fun onDestroy() {
        main.removeCallbacks(bubbleTimeout)
        panel?.release()
        playerView?.player = null
        DeviceBridge.current?.let {
            if (it.museScreen.get() === this) {
                it.museScreen.clear()
                it.screen = JSONObject().put("state", "hidden").put("job_id", job)
            }
        }
        super.onDestroy()
    }
}
