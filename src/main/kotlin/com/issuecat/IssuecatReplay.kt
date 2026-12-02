// 받는 곳: https://issuecat.com/sdk/IssuecatReplay.kt 옛 이름 MunjaekokReplay(패키지 net.hiniki.cuelen): 이미 붙은 앱은 옛 주소 /sdk/MunjaekokReplay.kt로 다시 받으면 코드를 고치지 않아도 그대로 돕니다. 두 파일을 같이 두지는 않습니다.
package com.issuecat

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.text.InputType
import android.util.Base64
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Collections
import java.util.WeakHashMap

/**
 * Issuecat 앱 화면 녹화 — 화면이 바뀌면 1초에 한 장까지 화면 그림(JPEG)을 찍어 5초마다 보냅니다. 안드로이드 기본 도구만 씁니다(라이브러리 없음).
 * 행동 보내기(IssuecatUsage.kt)와 같은 방문 번호로 보내야 운영 화면에서 한 방문의 녹화와 한 일이 같이 보입니다.
 * 비밀번호 칸(inputType password·autofillHints password/카드번호)은 저절로, 그 밖에 가릴 뷰(카드번호·API 키를 보이는 칸·라벨)는
 * hide(view)로 주면 그림을 만들 때 검게 칠합니다 — 그 글자는 기기 밖으로 나가지 않습니다.
 */
object IssuecatReplay {
    /** 찍는 간격(ms). 화면이 안 바뀌면 그 장은 안 보냅니다. */
    var intervalMs = 1000L
    /** JPEG 화질(0~100). 낮을수록 작습니다. */
    var quality = 30

    private val main = Handler(Looper.getMainLooper())
    private val work: Handler by lazy { Handler(HandlerThread("issuecat-replay").apply { start() }.looper) }
    private var endpoint = ""
    private var app = ""
    private var userAgent = ""
    private var visit: () -> Pair<String, String> = { "" to "" }
    private var current = WeakReference<Activity>(null)
    private val hidden = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val pending = mutableListOf<JSONObject>()   // work 스레드에서만 만집니다
    private var seq = 0
    @Volatile private var stopped = false
    @Volatile private var running = false
    private var lastJpeg = ByteArray(0)
    private var lastW = 0
    private var lastH = 0
    private var screenName = ""
    private var visitId = ""   // 쌓인 장의 방문 번호(로그아웃으로 바뀌면 앞 장은 앞 방문으로) — work 스레드에서만
    private val black = Paint().apply { color = Color.BLACK }

    /** Application.onCreate에서 한 번(행동 보내기와 같은 이름표). visit에는 `{ IssuecatUsage.ids }`를 줍니다. */
    fun start(application: Application, origin: String, installKey: String, app: String, userAgent: String, visit: () -> Pair<String, String>) {
        endpoint = "${origin.trimEnd('/')}/v1/ingest/t/$installKey/r"
        this.app = app
        this.userAgent = userAgent
        this.visit = visit
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { current = WeakReference(activity); watchTouches(activity.window) }
            override fun onActivityPaused(activity: Activity) { if (current.get() === activity) current = WeakReference(null); work.post { flushNow() } }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        if (!running) {
            running = true
            main.post(object : Runnable { override fun run() { if (running) { capture(); main.postDelayed(this, intervalMs) } } })
            work.post(object : Runnable { override fun run() { if (running) { flushNow(); work.postDelayed(this, 5000) } } })
        }
    }

    /** 녹화를 멈춥니다(다시 켜려면 start). */
    fun stop() { running = false; work.post { flushNow() } }

    /** 그림에서 검게 칠할 뷰. 뷰가 없어지면 저절로 빠집니다. */
    fun hide(view: View) { main.post { hidden.add(view) } }

    /** 지금 화면 이름(행동의 화면 이름과 같게). */
    fun screen(name: String) { main.post { screenName = name } }

    private fun isSecret(v: View): Boolean {
        if (v in hidden) return true
        if (Build.VERSION.SDK_INT >= 26) {
            val hints = v.autofillHints
            if (hints != null && hints.any { it == View.AUTOFILL_HINT_PASSWORD || it == View.AUTOFILL_HINT_CREDIT_CARD_NUMBER || it == View.AUTOFILL_HINT_CREDIT_CARD_SECURITY_CODE }) return true
        }
        if (v is TextView) {
            val t = v.inputType
            val variation = t and InputType.TYPE_MASK_VARIATION
            val cls = t and InputType.TYPE_MASK_CLASS
            if (cls == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) return true
            if (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true
        }
        return false
    }

    /** 가릴 뷰의 자리(창 안 화소) */
    private fun secretRects(root: View): List<IntArray> {
        val out = mutableListOf<IntArray>()
        val stack = ArrayDeque<View>().apply { add(root) }
        val at = IntArray(2)
        while (stack.isNotEmpty()) {
            val v = stack.removeLast()
            if (v.visibility != View.VISIBLE || v.alpha < 0.01f) continue
            if (isSecret(v)) { v.getLocationInWindow(at); out.add(intArrayOf(at[0], at[1], at[0] + v.width, at[1] + v.height)); continue }
            if (v is ViewGroup) for (i in 0 until v.childCount) stack.add(v.getChildAt(i))
        }
        return out
    }

    /** 화면 스레드에서 한 장 */
    private fun capture() {
        if (stopped) return
        val activity = current.get() ?: return
        val window = activity.window ?: return
        val root = window.decorView
        if (root.width == 0 || root.height == 0) return
        val density = root.resources.displayMetrics.density
        val w = (root.width / density).toInt().coerceAtLeast(1)   // 1dp = 1화소(선례와 같게)
        val h = (root.height / density).toInt().coerceAtLeast(1)
        val masks = secretRects(root)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val t = System.currentTimeMillis()
        val name = screenName
        val done = { ok: Boolean ->
            if (ok) {
                val c = Canvas(bitmap)
                for (r in masks) c.drawRect(r[0] / density, r[1] / density, r[2] / density, r[3] / density, black)
                work.post { encode(bitmap, w, h, t, name) }
            } else bitmap.recycle()
        }
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                PixelCopy.request(window, bitmap, { result -> done(result == PixelCopy.SUCCESS) }, main)
            } catch (e: IllegalArgumentException) { done(false) }
        } else {
            val c = Canvas(bitmap)
            c.scale(1f / density, 1f / density)
            root.draw(c)
            done(true)
        }
    }

    private fun encode(bitmap: Bitmap, w: Int, h: Int, t: Long, name: String) {
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
        bitmap.recycle()
        roll()
        if (bytes.contentEquals(lastJpeg) && w == lastW && h == lastH) return   // 화면이 안 바뀌었습니다
        if (w != lastW || h != lastH) pending.add(JSONObject().put("type", 4).put("timestamp", t).put("data", JSONObject().put("width", w).put("height", h).put("href", name)))
        lastJpeg = bytes; lastW = w; lastH = h
        val shot = JSONObject().put("id", 1).put("x", 0).put("y", 0).put("width", w).put("height", h).put("type", "screenshot")
            .put("base64", "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP))
        pending.add(JSONObject().put("type", 2).put("timestamp", t).put("data", JSONObject().put("wireframes", JSONArray().put(shot))))
    }

    /** 손가락이 닿고 뗀 자리: 창의 Window.Callback을 감싸 터치만 적고 그대로 넘깁니다. */
    private fun watchTouches(window: Window) {
        val inner = window.callback ?: return
        if (Proxy.isProxyClass(inner.javaClass)) return
        val density = window.decorView.resources.displayMetrics.density
        window.callback = Proxy.newProxyInstance(Window.Callback::class.java.classLoader, arrayOf(Window.Callback::class.java)) { _, method, args ->
            if (method.name == "dispatchTouchEvent" && args?.getOrNull(0) is MotionEvent) {
                val e = args[0] as MotionEvent
                val type = when (e.actionMasked) { MotionEvent.ACTION_DOWN -> 7; MotionEvent.ACTION_UP -> 9; else -> 0 }
                if (type != 0) {
                    val x = e.x / density; val y = e.y / density; val t = System.currentTimeMillis()
                    work.post { roll(); pending.add(JSONObject().put("type", 3).put("timestamp", t).put("data", JSONObject().put("source", 2).put("type", type).put("id", 0).put("x", x).put("y", y))) }
                }
            }
            if (args == null) method.invoke(inner) else method.invoke(inner, *args)
        } as Window.Callback
    }

    /** 쌓인 장을 보냅니다(work 스레드). */
    private fun flushNow() {
        if (stopped || pending.isEmpty()) return
        val events = JSONArray(pending.toList())
        pending.clear()
        post(events, seq++, visitId)   // 조각 순번: 같은 순번을 다시 보내도 한 번만 저장됩니다
    }

    /** 방문이 바뀌었으면(로그아웃) 쌓인 장은 앞 방문으로 보내고, 새 방문은 순번 0·첫 장부터 다시 찍습니다(work 스레드). */
    private fun roll() {
        val now = visit().second
        if (now == visitId) return
        if (pending.isNotEmpty() && visitId.isNotEmpty()) post(JSONArray(pending.toList()), seq, visitId)
        pending.clear()
        seq = 0
        lastJpeg = ByteArray(0); lastW = 0; lastH = 0
        visitId = now
    }

    private var fullVisit = "" // 녹화 상한(402)을 받은 방문 — 그 방문 동안은 안 보냅니다(work 스레드)

    private fun post(events: JSONArray, q: Int, session: String) {
        if (session.isEmpty() || endpoint.isEmpty() || session == fullVisit) return
        var first = Long.MAX_VALUE; var last = 0L
        for (i in 0 until events.length()) { val t = events.getJSONObject(i).getLong("timestamp"); first = minOf(first, t); last = maxOf(last, t) }
        val enc = { s: String -> URLEncoder.encode(s, "UTF-8") }
        val url = "$endpoint?s=${enc(session)}&w=${enc(session)}&q=$q&a=$first&b=$last&app=${enc(app)}"
        val status = try {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("User-Agent", userAgent)
                conn.outputStream.use { it.write(events.toString().toByteArray()) }
                conn.responseCode
            } finally { conn.disconnect() }
        } catch (e: IOException) { 0 }
        when (status) {
            401, 403 -> { stopped = true; running = false; pending.clear() }   // 모르는 설치키·꺼진 서비스: 더 보내도 같습니다
            402 -> { fullVisit = session; if (visitId == session) pending.clear() }  // 이달 녹화 상한: 이 방문 동안은 녹화를 보내지 않습니다(다음 방문은 다시 해 봅니다)
            in 200..299, 400, 413 -> Unit                                      // 받았거나, 이 조각은 받을 수 없어서 버립니다
            else -> work.postDelayed({ if (!stopped) post(events, q, session) }, 10_000) // 인터넷 없음·408·429·5xx: 같은 방문·같은 순번으로 다시
        }
    }
}
