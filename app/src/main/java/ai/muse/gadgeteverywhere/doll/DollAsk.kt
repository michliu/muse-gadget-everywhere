package ai.muse.gadgeteverywhere.doll

import android.content.Context
import android.os.Handler
import android.os.Looper
import ai.muse.gadgeteverywhere.AppSettings
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * 「詢問 Muse」client (fork.6), ported from the owner's FloatLayer
 * MuseClient: the question goes to the owner's doll Worker, which wakes
 * Muse; the app polls for the answer. Zero dependencies.
 *
 *   POST {base}/v1/doll/ask     Authorization: Bearer <doll token>
 *        body {"question":"..."} -> 202 {"id":"<uuid>"}
 *                                   or 200 {"status":"done","answer":"..."}
 *   GET  {base}/v1/doll/answer?id=<uuid>   same Bearer
 *        -> {"status":"pending"} | {"status":"done","answer":"..."}
 *         | {"status":"error","error":"..."}
 * Poll every ~2 s, 180 s total. The URL and token live only in the
 * app's private settings (entered in Settings); never in code.
 */
object DollAsk {
    const val URL_KEY = "doll_worker_url"
    const val TOKEN_KEY = "doll_worker_token"
    const val TTS_KEY = "doll_tts"

    private val main = Handler(Looper.getMainLooper())
    private const val POLL_INTERVAL_MS = 2_000L
    private const val TOTAL_TIMEOUT_MS = 180_000L

    fun configured(context: Context): Boolean {
        val config = AppSettings.read(context)
        return config.optString(URL_KEY).isNotBlank() && config.optString(TOKEN_KEY).isNotBlank()
    }

    fun ask(context: Context, question: String, onReply: (String) -> Unit, onError: (String) -> Unit) {
        val config = AppSettings.read(context)
        val baseUrl = config.optString(URL_KEY).trim()
        val token = config.optString(TOKEN_KEY).trim()
        Thread {
            try {
                val answer = askSync(baseUrl, token, question)
                main.post { onReply(answer) }
            } catch (e: Exception) {
                val msg = e.message ?: e.toString()
                main.post { onError(msg) }
            }
        }.start()
    }

    private fun askSync(baseUrl: String, token: String, question: String): String {
        val base = baseUrl.replace(Regex("/+$"), "")
        val deadline = System.currentTimeMillis() + TOTAL_TIMEOUT_MS
        val body = JSONObject().put("question", question)
        val resp = httpJson("POST", "$base/v1/doll/ask", token, body.toString())
        extractDone(resp)?.let { return it }
        val id = resp.optString("id", "")
        if (id.isEmpty()) throw IllegalStateException("Worker 回應缺少 id：$resp")
        val answerUrl = "$base/v1/doll/answer?id=" + URLEncoder.encode(id, "UTF-8")
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(POLL_INTERVAL_MS)
            val poll = httpJson("GET", answerUrl, token, null)
            when (poll.optString("status", "")) {
                "done" -> {
                    val answer = poll.optString("answer", "").trim()
                    if (answer.isEmpty()) throw IllegalStateException("Muse 沒有回覆文字")
                    return answer
                }
                "error" -> throw IllegalStateException(poll.optString("error", "Muse 處理失敗"))
                // pending or unknown: keep polling until the deadline
            }
        }
        throw IllegalStateException("等 Muse 回覆逾時（180 秒）")
    }

    /** The answer when the POST already carries it, else null (poll). */
    private fun extractDone(resp: JSONObject): String? = when (resp.optString("status", "")) {
        "done" -> {
            val answer = resp.optString("answer", "").trim()
            if (answer.isEmpty()) throw IllegalStateException("Muse 沒有回覆文字")
            answer
        }
        "error" -> throw IllegalStateException(resp.optString("error", "Muse 處理失敗"))
        else -> null
    }

    private fun httpJson(method: String, url: String, token: String, jsonBody: String?): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Accept", "application/json")
        if (jsonBody != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { os: OutputStream -> os.write(jsonBody.toByteArray(StandardCharsets.UTF_8)) }
        }
        val code = conn.responseCode
        val text = readAll(if (code in 200..299) conn.inputStream else conn.errorStream)
        if (code !in 200..299) {
            var detail = text
            try {
                val err = JSONObject(text)
                detail = err.optString("error", err.optString("message", text))
            } catch (_: Exception) { }
            if (code == 401 || code == 403) throw IllegalStateException("doll token 不正確（HTTP $code）")
            throw IllegalStateException("Worker HTTP $code：$detail")
        }
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            throw IllegalStateException("Worker 回應不是 JSON：$text")
        }
    }

    private fun readAll(input: InputStream?): String {
        if (input == null) return ""
        return BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
            buildString { reader.forEachLine { append(it) } }
        }
    }
}
