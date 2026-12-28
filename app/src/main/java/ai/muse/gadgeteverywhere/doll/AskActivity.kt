package ai.muse.gadgeteverywhere.doll

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import ai.muse.gadgeteverywhere.R
import ai.muse.gadgeteverywhere.Ui

/**
 * Ask Muse (fork.6): tapping the robot opens this small input screen
 * when a doll Worker is configured and no fresh card is behind the
 * bubble. Sending closes the screen at once; the bubble shows the
 * thinking state, then the answer. The mic button fills the field
 * with the system speech recognizer, like the chat page dictation.
 */
class AskActivity : Activity() {
    private lateinit var input: EditText

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        input = Ui.field(this, getString(R.string.doll_ask_hint), multiline = true).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            maxLines = 5
            gravity = Gravity.TOP
        }
        val buttons = Ui.actions(
            this,
            Ui.secondaryButton(this, getString(R.string.doll_ask_mic)).apply {
                setOnClickListener { dictate() }
            },
            Ui.secondaryButton(this, getString(R.string.doll_ask_cancel)).apply {
                setOnClickListener { finish() }
            },
            Ui.primaryButton(this, getString(R.string.doll_ask_send)).apply {
                setOnClickListener { send() }
            },
        )
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
            addView(Ui.twoToneTitle(this@AskActivity, getString(R.string.doll_ask_title), "", 22f))
            addView(input)
            addView(buttons)
        }
        setContentView(content)
        input.requestFocus()
    }

    private fun send() {
        val question = input.text.toString().trim()
        if (question.isEmpty()) {
            Toast.makeText(this, R.string.doll_ask_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val app = applicationContext
        DollOverlay.askStarted(app, question)
        DollAsk.ask(app, question,
            onReply = { answer -> DollOverlay.askAnswer(app, answer) },
            onError = { message -> DollOverlay.askError(app, message) },
        )
        finish()
    }

    private fun dictate() {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM),
                DICTATE,
            )
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.doll_ask_no_mic, Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != DICTATE || resultCode != RESULT_OK) return
        val spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
        if (spoken.isBlank()) return
        val existing = input.text.toString().trim()
        input.setText(if (existing.isEmpty()) spoken else "$existing $spoken")
        input.setSelection(input.text.length)
    }

    companion object {
        private const val DICTATE = 71
    }
}
