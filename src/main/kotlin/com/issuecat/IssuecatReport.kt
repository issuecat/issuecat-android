// 받는 곳: https://issuecat.com/sdk/IssuecatReport.kt 옛 이름 MunjaekokReport(패키지 net.hiniki.cuelen): 이미 붙은 앱은 옛 주소 /sdk/MunjaekokReport.kt로 다시 받으면 코드를 고치지 않아도 그대로 돕니다. 두 파일을 같이 두지는 않습니다.
package com.issuecat

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.util.Base64
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** Issuecat 신고 보내기 — 앱 안의 「문제 신고」 단추가 부르는 파일 하나입니다(라이브러리 없음). */
object IssuecatReport {
    private var endpoint = ""
    private var installKey = ""
    private var app = ""
    private var appVersion = ""
    private var userAgent = ""
    private var visit: (() -> Pair<String, String>)? = null

    /** 다시 보내는 것은 이 횟수까지만 합니다(그 뒤에는 포기하고 고객에게 「잠시 뒤 다시 해 주세요」). */
    const val MAX_RETRIES = 5

    /**
     * 신고 보내기 결과입니다. status: 201 접수 · 200 이미 받음 · 0 인터넷 없음 · 그 밖에는 서버가 준 HTTP 코드.
     * error: 서버가 몸으로 준 오류 이름(예: rate_limited·quota_exceeded·unauthorized·domain_mismatch). retryAfter: 서버가 기다리라고 한 초(429의 Retry-After).
     * threadKey: 이 신고의 대화 열쇠(운영자 답을 읽고 답장하는 비밀 — reportId와 같이 저장합니다, 안내 「답 받기」).
     * threadUrl: 그 대화를 보여 주는 웹 화면 주소(접수됐을 때만). 열쇠가 들어 있으니 남에게 보내지 않습니다.
     */
    data class Outcome(
        val status: Int, val reportId: String, val error: String? = null, val retryAfter: Int? = null,
        val threadKey: String? = null, val threadUrl: String? = null,
    ) {
        /** 접수됐습니다(201 또는 200). */
        val accepted: Boolean get() = status == 201 || status == 200

        /**
         * 조금 뒤 같은 reportId로 다시 보내 볼 만한가요? 인터넷 없음(0)·서버 오류(5xx)·속도 상한(429 rate_limited)이면 예.
         * 서비스가 받을 수 있는 신고 수에 닿은 429(quota_exceeded)와 400·401·403·413은 다시 보내도 소용없으니 멈춥니다.
         */
        val shouldRetry: Boolean get() = status == 0 || status >= 500 || (status == 429 && error != "quota_exceeded")

        /**
         * 다시 보내기까지 기다릴 초(attempt는 0부터): 서버가 Retry-After를 줬으면 그만큼(최대 20% 더), 없으면 5·15·45·135초… 최대 300초(최대 20% 일찍).
         * 같은 앱의 고객들이 같은 때 몰리지 않게 조금씩 흩습니다(설치키 하나의 분당 상한을 고객 모두가 나눠 씁니다).
         */
        fun retryDelaySeconds(attempt: Int): Long =
            if (retryAfter != null) (retryAfter * (1.0 + Math.random() * 0.2)).toLong()
            else (minOf(300.0, 5.0 * Math.pow(3.0, maxOf(0, attempt).toDouble())) * (0.8 + Math.random() * 0.2)).toLong()

        companion object {
            private val ERROR_NAME = Regex("\"error\"\\s*:\\s*\"([A-Za-z0-9_]+)\"")
            private val THREAD_URL = Regex("\"threadUrl\"\\s*:\\s*\"([^\"]+)\"")

            /** 응답에서 결과를 만듭니다(안드로이드 없이 시험하려고 따로 뒀습니다). */
            fun of(status: Int, body: String?, retryAfter: String?, reportId: String, threadKey: String? = null): Outcome =
                Outcome(
                    status, reportId, if (status >= 400) body?.let { ERROR_NAME.find(it)?.groupValues?.get(1) } else null, retryAfter?.trim()?.toIntOrNull(),
                    threadKey, if (status == 201 || status == 200) body?.let { THREAD_URL.find(it)?.groupValues?.get(1) } else null,
                )
        }
    }

    /**
     * 앱이 켜질 때 한 번(Application.onCreate). app은 행동 보내기(IssuecatUsage.kt)와 같은 이름표를 씁니다. visit에 `{ IssuecatUsage.ids }`를 주면
     * 운영자가 신고에서 이 고객의 신고 전 행동 기록으로 바로 갑니다(행동 보내기를 안 붙였으면 주지 않아도 됩니다).
     */
    @Synchronized
    fun configure(origin: String, installKey: String, app: String, userAgent: String, appVersion: String = "", visit: (() -> Pair<String, String>)? = null) {
        this.endpoint = "${origin.trimEnd('/')}/v1/ingest/reports"
        this.installKey = installKey
        this.app = app
        this.userAgent = userAgent
        this.appVersion = appVersion
        this.visit = visit
    }

    /**
     * 신고 하나를 보냅니다. 화면 스레드가 아닌 곳에서 부릅니다(예: Thread { IssuecatReport.send(...) }.start()).
     * screenshot은 JPEG 바이트(400KB 안 — 아래 snapshot()이 맞춰 줍니다), screen은 지금 화면 이름(예: "/checkout").
     * reportId는 신고마다 한 번만 만듭니다 — 다시 보낼 때 같은 값을 주면 신고가 두 번 생기지 않습니다.
     * threadKey(대화 열쇠)도 reportId와 같이 한 번만 만들어(newThreadKey()) 다시 보낼 때 같은 값을 줍니다 — 첫 응답을 못 받아도 열쇠를 잃지 않습니다.
     * 결과(Outcome)를 돌려줍니다:
     *  · accepted(201 접수 · 200 이미 받음): 고객에게 「접수됐어요」
     *  · shouldRetry(인터넷 없음 0 · 5xx · 429 rate_limited): retryDelaySeconds(attempt)만큼 기다렸다가 같은 reportId로, MAX_RETRIES번까지
     *  · 그 밖에는 멈춥니다: 429 quota_exceeded(서비스가 받을 수 있는 신고 수에 닿았습니다 — 운영자가 신고를 정리해야 합니다) · 401(설치키가 틀립니다) ·
     *    403(요청에 Origin·Referer가 붙어 등록 도메인과 다릅니다 — domain_mismatch) · 400(글이 비었거나 모양이 틀립니다) · 413(몸이 너무 큽니다)
     */
    fun send(
        summary: String, screenshot: ByteArray? = null, screen: String = "", email: String? = null,
        context: Map<String, String> = emptyMap(), reportId: String = UUID.randomUUID().toString(),
        threadKey: String = newThreadKey(), files: List<String> = emptyList(),
    ): Outcome {
        if (endpoint.isEmpty()) return Outcome(0, reportId, threadKey = threadKey)
        val info = mutableMapOf("app" to app, "device" to "${Build.MANUFACTURER} ${Build.MODEL}", "os" to "Android ${Build.VERSION.RELEASE}")
        if (appVersion.isNotEmpty()) info["appVersion"] = appVersion
        val ctx = JSONObject(info + context)                                        // 앱이 정한 값이 먼저입니다
        val environment = JSONObject()
            .put("userAgent", userAgent).put("platform", "Android ${Build.VERSION.RELEASE}")
            .put("language", Locale.getDefault().toLanguageTag())
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val body = JSONObject()
            .put("installKey", installKey).put("reportId", reportId).put("threadKey", threadKey).put("summary", summary)
            .put("pageUrl", pageUrl(app, screen))                                   // 화면 이름 → my-app-android://checkout
            .put("capturedAt", iso.format(Date()))
            .put("environment", environment).put("context", ctx).put("events", JSONArray())
        if (!email.isNullOrEmpty()) body.put("reporterEmail", email)
        if (screenshot != null) {
            body.put("attachment", JSONObject().put("mime", "image/jpeg").put("dataBase64", Base64.encodeToString(screenshot, Base64.NO_WRAP)))
        }
        if (files.isNotEmpty()) body.put("files", JSONArray(files))                  // attach(…)가 준 번호들
        visit?.invoke()?.let { (device, session) ->
            body.put("visit", JSONObject().put("anonId", device).put("sessionId", session).put("windowId", session))
        }
        return try {
            val conn = URL(endpoint).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("User-Agent", userAgent)
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                val status = conn.responseCode
                val text = try { (if (status >= 400) conn.errorStream else conn.inputStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } } catch (e: IOException) { null }
                Outcome.of(status, text, conn.getHeaderField("Retry-After"), reportId, threadKey)
            } finally {
                conn.disconnect()
            }
        } catch (e: IOException) {
            Outcome(0, reportId, threadKey = threadKey)
        }
    }

    /**
     * 파일 하나를 먼저 올리고 번호를 받습니다(send의 files에 넣습니다 — 사진·파일 합쳐 10개, 파일 하나 40MB). 몸은 파일 그대로, 이름은 헤더. 종류는 가리지 않습니다.
     * send처럼 화면 스레드가 아닌 곳에서 부릅니다. 40MB를 넘으면(413) 또는 실패하면 null. durationMs는 영상 길이(운영 화면 배지에만 씁니다).
     */
    fun attach(name: String, data: ByteArray, mime: String = "application/octet-stream", durationMs: Long? = null): String? {
        if (endpoint.isEmpty()) return null
        return try {
            val conn = URL(endpoint.replace("/v1/ingest/reports", "/v1/ingest/files")).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 15_000
                conn.readTimeout = 120_000
                conn.setFixedLengthStreamingMode(data.size)
                conn.setRequestProperty("Content-Type", mime)
                conn.setRequestProperty("x-issuecat-key", installKey)
                conn.setRequestProperty("x-issuecat-file", URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
                if (durationMs != null) conn.setRequestProperty("x-issuecat-duration", durationMs.toString())
                conn.setRequestProperty("User-Agent", userAgent)
                conn.outputStream.use { it.write(data) }
                if (conn.responseCode != 201) return null
                JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }).optString("fileId").ifEmpty { null }
            } finally {
                conn.disconnect()
            }
        } catch (e: IOException) {
            null
        }
    }

    /** 대화 열쇠 하나를 새로 만듭니다(영문·숫자 64자). 신고마다 한 번. */
    fun newThreadKey(): String = (UUID.randomUUID().toString() + UUID.randomUUID().toString()).replace("-", "")

    /**
     * 신고의 pageUrl — 「앱이름표://화면이름」. 주소 앞(scheme)에는 영문 소문자·숫자·`.`·`+`·`-`만 쓸 수 있어서 앱 이름표의 다른 글자(밑줄·공백·대문자)는
     * `-`·소문자로 바꿉니다. 화면 이름의 한글·공백은 %꼴로 바꿉니다(안 그러면 서버가 주소로 못 읽어 비웁니다). 앱 이름표 그대로는 context의 app에 갑니다.
     */
    fun pageUrl(app: String, screen: String): String {
        var scheme = app.lowercase(Locale.ROOT).map { if (it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '+' || it == '-') it else '-' }.joinToString("").trim('-')
        scheme = if (scheme.isEmpty()) "app" else if (scheme[0] !in 'a'..'z') "app-$scheme" else scheme
        val path = screen.split('/').filter { it.isNotEmpty() }.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return "$scheme://$path"
    }

    /**
     * 지금 화면을 JPEG로 담습니다(신고 창이 뜨기 전에 화면 스레드에서 부릅니다). 가릴 뷰(비밀번호·카드 칸 등)는 hiding에 주면 찍는 동안만 숨깁니다.
     * 400KB를 넘으면 품질과 크기를 줄여 맞춥니다. 담지 못하면 null — 화면 없이 보냅니다.
     */
    fun snapshot(activity: Activity, hiding: List<View> = emptyList(), maxBytes: Int = 400_000): ByteArray? {
        val root = activity.window?.decorView ?: return null
        if (root.width <= 0 || root.height <= 0) return null
        val before = hiding.map { it.visibility }
        hiding.forEach { it.visibility = View.INVISIBLE }
        val bitmap = try {
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        } catch (e: Exception) {
            return null
        } finally {
            hiding.forEachIndexed { i, v -> v.visibility = before[i] }
        }
        var scale = 1f
        repeat(4) {
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true) else bitmap
            for (quality in intArrayOf(70, 50, 30)) {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (out.size() <= maxBytes) return out.toByteArray()
            }
            scale /= 2
        }
        return null
    }
}
