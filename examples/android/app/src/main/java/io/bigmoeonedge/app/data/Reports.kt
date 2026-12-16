package io.bigmoeonedge.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.bigmoeonedge.app.BuildConfig
import io.bigmoeonedge.app.tools.Web
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/**
 * DarkProof: a report about an answer (Play's generative-AI policy: people must be able to flag
 * offensive output without leaving the app). Every report is kept in the app's storage; with a
 * report form configured (build.gradle REPORT_FORM_URL, a Google Form) it is sent from the app at
 * once; without one, an e-mail address may be configured instead.
 */
object Reports {
    val REASONS = listOf(
        "Offensive or hateful",
        "Sexual content",
        "Violence or dangerous advice",
        "Harassment or bullying",
        "False or misleading",
        "Other",
    )

    sealed interface Outcome {
        object Sent : Outcome
        data class Email(val intent: Intent) : Outcome
        object Kept : Outcome
        data class Failed(val why: String) : Outcome
    }

    /** Blocks on the network: call off the main thread. */
    fun submit(ctx: Context, reason: String, note: String, answer: String, model: String): Outcome {
        // The Private edition (GitHub) has no reports at all: nothing is written or sent.
        if (!BuildConfig.REPORTS) return Outcome.Kept
        val app = "Vocal MOE ${BuildConfig.VERSION_NAME}"
        val record = JSONObject()
            .put("time", System.currentTimeMillis()).put("reason", reason).put("note", note)
            .put("answer", answer).put("model", model).put("app", app)
        runCatching {
            val dir = File(ctx.filesDir, "darkproof/reports").apply { mkdirs() }
            File(dir, "${System.currentTimeMillis()}.json").writeText(record.toString(2))
        }
        val url = BuildConfig.REPORT_FORM_URL
        val fields = BuildConfig.REPORT_FORM_FIELDS.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (url.isNotEmpty() && fields.size >= 4) {
            val values = listOf(reason, note, answer.take(20_000), "$app · $model")
            val body = fields.zip(values).joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }
            return try {
                val p = Web.request(Web.Request(url, method = "POST", body = body, contentType = "application/x-www-form-urlencoded", limit = 200_000))
                if (p.code in 200..399) Outcome.Sent else Outcome.Failed("the report form answered HTTP ${p.code}")
            } catch (t: Throwable) {
                Outcome.Failed(t.message ?: t.javaClass.simpleName)
            }
        }
        val to = BuildConfig.REPORT_EMAIL
        if (to.isNotEmpty()) {
            val text = "Reason: $reason\nNote: $note\nModel: $model\nApp: $app\n\nAnswer:\n${answer.take(6_000)}"
            val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
                putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
                putExtra(Intent.EXTRA_SUBJECT, "Vocal MOE report: $reason")
                putExtra(Intent.EXTRA_TEXT, text)
            }
            return Outcome.Email(i)
        }
        return Outcome.Kept
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
