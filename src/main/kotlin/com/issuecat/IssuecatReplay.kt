// 받는 곳: https://issuecat.com/sdk/IssuecatReplay.kt 옛 이름 MunjaekokReplay(패키지 net.hiniki.cuelen): 이미 붙은 앱은 옛 주소 /sdk/MunjaekokReplay.kt로 다시 받으면 코드를 고치지 않아도 그대로 돕니다. 두 파일을 같이 두지는 않습니다.
package com.issuecat

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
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
 * 행동 보내기(IssuecatUsage.kt)와 같이 넣으면 IssuecatUsage.configure 한 번으로 녹화도 저절로 시작합니다(같은 방문 번호 — 운영 화면에서 한 방문의 녹화와 한 일이 같이 보입니다).
 * 켜고 끄기·양·가림은 운영 화면 설정(기록 수집 › 「녹화 양」·「화면 가림」)을 앱이 켤 때 받아 따릅니다 — 앱 새 판 없이 바꿉니다(PostHog 모바일 원격 설정과 같은 방식).
 *   녹화 양: 모든 방문 · 일부만(비율) · 오류가 난 방문만(문제가 난 순간 30초 앞부터) · 끄기. 「이 화면은 녹화하지 않기」는 화면 이름(screen에 준 이름)으로 맞춥니다.
 *   화면 가림: 보통은 비밀번호 칸(inputType password·autofillHints 비밀번호/카드번호)·hide(view)로 준 뷰·「가릴 곳 더하기」에 적은 이름표(tag 글·contentDescription·뷰 id 이름)를
 *   검게 칠합니다. 엄격이면 글자 칸(TextView·EditText)을 모두 칠하고, Jetpack Compose 화면은 글자를 따로 못 찾아 화면 통째로 칠합니다.
 *   앱 안 웹 화면(WebView·GeckoView)은 세기와 상관없이 통째로 칠합니다(Sentry 모바일 리플레이 기본값) — 보여도 되면 maskWebViews = false 또는 show(webView).
 *   칠한 곳의 글자는 기기 밖으로 나가지 않습니다.
 */
object IssuecatReplay {
    /** 이 파일의 판 — 설정을 받을 때 서버에 알립니다(패키지는 패키지 판으로 찍습니다) */
    const val SDK_VERSION = "1.5.0"
    /** 찍는 간격(ms). 화면이 안 바뀌면 그 장은 안 보냅니다. */
    var intervalMs = 1000L
    /** JPEG 화질(0~100). 낮을수록 작습니다. */
    var quality = 30
    /** 앱 안 웹 화면(WebView·GeckoView)을 통째로 칠합니다(기본 true). 웹뷰 안 글을 녹화에 보여도 되는 앱만 false로 — 하나만 풀려면 show(webView). */
    @Volatile var maskWebViews = true

    /** 운영 화면 설정 한 벌(/v1/ingest/t/<설치키>/config) */
    private class Remote(val known: Boolean, val on: Boolean, val mode: String, val rate: Double, val pages: List<String>, val strict: Boolean, val hide: Set<String>, val show: Set<String>) {
        companion object {
            val UNKNOWN = Remote(false, true, "all", 100.0, emptyList(), false, emptySet(), emptySet())
            /** 설정 길이 없는 옛 서버: 지금까지처럼 모든 방문 */
            val LEGACY = Remote(true, true, "all", 100.0, emptyList(), false, emptySet(), emptySet())
            fun parse(text: String?): Remote? = runCatching {
                val o = JSONObject(text ?: return null)
                val r = o.getJSONObject("replay")
                val m = o.optJSONObject("mask") ?: JSONObject()
                val list = { a: JSONArray? -> (0 until (a?.length() ?: 0)).map { a!!.getString(it) } }
                Remote(true, r.optBoolean("on", true), r.optString("mode", "all"), r.optDouble("rate", 100.0),
                    list(r.optJSONArray("pages")).map { IssuecatReplay.screenKey(it) }, m.optString("level") == "strict",
                    list(m.optJSONArray("hide")).toSet(), list(m.optJSONArray("show")).toSet())
            }.getOrNull()
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val work: Handler by lazy { Handler(HandlerThread("issuecat-replay").apply { start() }.looper) }
    private var endpoint = ""
    private var configUrl = ""
    private var app = ""
    private var userAgent = ""
    private var prefs: SharedPreferences? = null
    private var visit: () -> Pair<String, String> = { "" to "" }
    private var current = WeakReference<Activity>(null)
    private val hidden = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val shown = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val pending = mutableListOf<JSONObject>()   // work 스레드에서만 만집니다
    private val hold = mutableListOf<JSONObject>()      // 아직 안 보내고 쥔 줄(설정을 받기 전·「오류가 난 방문만」의 문제 전) — 마지막 30초 + 그 앞 마지막 한 장(work 스레드)
    private var seq = 0
    @Volatile private var stopped = false
    @Volatile private var running = false
    @Volatile private var userStopped = false           // 앱이 stop()을 불렀다
    @Volatile private var cfg = Remote.UNKNOWN
    @Volatile private var skipVisit = false             // 「일부만」에서 빠진 방문 — 찍지 않습니다
    private var troubled = false                        // 「오류가 난 방문만」: 이 방문에서 문제가 났다(work 스레드)
    private var configRetryMs = 30_000L
    private var listening = false
    private var lastJpeg = ByteArray(0)
    private var lastW = 0
    private var lastH = 0
    @Volatile private var screenName = ""
    private var wasOffPage = false
    private var visitId = ""   // 쌓인 장의 방문 번호(로그아웃으로 바뀌면 앞 장은 앞 방문으로) — work 스레드에서만
    private val black = Paint().apply { color = Color.BLACK }

    /**
     * Application.onCreate에서 한 번(행동 보내기와 같은 이름표). visit에는 `{ IssuecatUsage.ids }`를 줍니다.
     * IssuecatUsage.kt를 같이 넣었으면 IssuecatUsage.configure가 이것을 저절로 부릅니다 — 따로 불러도 한 번만 시작합니다.
     */
    fun start(application: Application, origin: String, installKey: String, app: String, userAgent: String, visit: () -> Pair<String, String>) {
        val base = origin.trimEnd('/')
        endpoint = "$base/v1/ingest/t/$installKey/r"
        val enc = { s: String -> URLEncoder.encode(s, "UTF-8") }
        configUrl = "$base/v1/ingest/t/$installKey/config?app=${enc(app)}&v=${enc(SDK_VERSION)}"
        this.app = app
        this.userAgent = userAgent
        this.visit = visit
        userStopped = false
        val p = application.getSharedPreferences("issuecat.replay", Context.MODE_PRIVATE)
        prefs = p
        if (!listening) {
            listening = true
            // 지난 실행에 받은 설정을 먼저 씁니다(받기 전에도 끄기·가림을 따르게). 없으면 받을 때까지 찍은 장을 쥐고만 있습니다
            Remote.parse(p.getString("config.$installKey", null))?.let { r -> work.post { apply(r) } }
            application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) { current = WeakReference(activity); watchTouches(activity.window) }
                override fun onActivityPaused(activity: Activity) { if (current.get() === activity) current = WeakReference(null); work.post { flushNow() } }
                override fun onActivityCreated(activity: Activity, state: Bundle?) {}
                override fun onActivityStarted(activity: Activity) {}
                override fun onActivityStopped(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
                override fun onActivityDestroyed(activity: Activity) {}
            })
        }
        work.post { fetchConfig("config.$installKey") }
        if (!running) {
            running = true
            main.post(object : Runnable { override fun run() { if (running) { capture(); main.postDelayed(this, intervalMs) } } })
            work.post(object : Runnable { override fun run() { if (running) { flushNow(); work.postDelayed(this, 5000) } } })
        }
    }

    /** IssuecatUsage.configure가 이름으로 찾아 부르는 길(같은 앱에 이 파일이 있을 때만) */
    @JvmStatic
    fun issuecatAutoStart(context: Context, origin: String, installKey: String, app: String, userAgent: String, visit: Function0<*>) {
        val application = context.applicationContext as? Application ?: return
        if (userStopped) return                // 앱이 stop()한 녹화는 이용 기록을 다시 configure해도 켜지 않습니다
        start(application, origin, installKey, app, userAgent) {
            @Suppress("UNCHECKED_CAST")
            (visit.invoke() as? Pair<String, String>) ?: ("" to "")
        }
    }

    /** 녹화를 멈춥니다(다시 켜려면 start). 운영 화면 설정이 켜져 있어도 이 실행 동안은 다시 켜지 않습니다. */
    fun stop() { userStopped = true; running = false; work.post { flushNow() } }

    /** 그림에서 검게 칠할 뷰(카드번호·API 키를 보이는 칸·라벨). 뷰가 없어지면 저절로 빠집니다. */
    fun hide(view: View) { main.post { hidden.add(view) } }

    /** 칠하지 않을 뷰(엄격의 글자 칸·웹뷰를 이 뷰와 그 안만 풉니다). 비밀번호 칸·hide로 준 뷰는 그 안에 있어도 칠합니다. */
    fun show(view: View) { main.post { shown.add(view) } }

    /** 지금 화면 이름(행동의 화면 이름과 같게). 녹화 칸 위에 보이고 「이 화면은 녹화하지 않기」를 이 이름으로 맞춥니다. IssuecatUsage.screen을 쓰면 저절로 옵니다. */
    @JvmStatic
    fun screen(name: String) { screenName = name }

    /** 문제가 났다고 알립니다(「오류가 난 방문만」 녹화에서 이 방문을 30초 앞부터 보냅니다). IssuecatUsage의 실패한 작업·\$error·실패한 \$api는 저절로 알립니다. */
    @JvmStatic
    fun trouble() {
        work.post {
            roll()
            if (troubled) return@post
            troubled = true                    // 설정을 받기 전에 난 문제도 적어 둡니다 — 「오류가 난 방문만」 설정이 오면 그때 보냅니다
            if (cfg.known && cfg.mode == "error") releaseHold()
        }
    }

    /** 화면 이름 → 맞추기 열쇠: 앞에 「/」, 끝의 「/」·「*」 없이, 작은 글자로(웹의 「이 화면은 녹화하지 않기」와 같은 맞추기) */
    private fun screenKey(raw: String): String {
        var s = raw.trim().lowercase().trimEnd('*')
        while (s.length > 1 && s.endsWith("/")) s = s.dropLast(1)
        return if (s.startsWith("/")) s else "/$s"
    }
    private fun offPage(name: String, pages: List<String>): Boolean {
        if (pages.isEmpty() || name.isEmpty()) return false
        val n = screenKey(name)
        return pages.any { it == "/" || n == it || n.startsWith("$it/") }
    }
    /** 방문 번호 → 0~9999(FNV-1a, 웹 수집기와 같은 셈) — 「일부만」에서 같은 방문은 늘 같은 쪽 */
    private fun bucket(id: String): Int {
        var h = 0x811c9dc5.toInt()
        for (c in id) { h = h xor c.code; h *= 0x01000193 }
        return (h.toLong() and 0xffffffffL).rem(10000).toInt()
    }
    private fun sampledOut(r: Remote, id: String) = r.known && r.mode == "sample" && bucket(id).toDouble() >= r.rate * 100

    // ── 설정 받기(work 스레드) ──

    private fun fetchConfig(key: String) {
        if (configUrl.isEmpty()) return
        var body: String? = null
        val status = try {
            val conn = URL(configUrl).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000; conn.readTimeout = 15_000
                conn.setRequestProperty("User-Agent", userAgent)
                val code = conn.responseCode
                if (code == 200) body = conn.inputStream.bufferedReader().use { it.readText() }
                code
            } finally { conn.disconnect() }
        } catch (e: IOException) { 0 }
        when (status) {
            200 -> {
                val r = Remote.parse(body)
                if (r != null) prefs?.edit()?.putString(key, body)?.apply()
                apply(r ?: Remote.LEGACY)
            }
            401 -> { stopped = true; running = false; hold.clear(); pending.clear() }   // 모르는 설치키: 받기도 거절합니다
            404, 405 -> apply(Remote.LEGACY)                                           // 설정 길이 없는 옛 서버: 지금까지처럼
            else -> {                                                                   // 인터넷 없음·5xx: 받은 설정이 있으면 그대로, 없으면 쥔 채로 조금 뒤 다시
                val wait = configRetryMs
                configRetryMs = minOf(configRetryMs * 2, 600_000L)
                work.postDelayed({ if (!stopped) fetchConfig(key) }, wait)
            }
        }
    }

    /** 새 설정을 씁니다(work 스레드): 쥔 줄을 보내거나 버립니다 */
    private fun apply(r: Remote) {
        cfg = r
        roll()
        val skip = sampledOut(r, visitId)
        skipVisit = skip
        if (!r.on || skip || userStopped) { hold.clear(); if (!r.on) pending.clear() }
        else if (r.mode != "error" || troubled) releaseHold()
    }

    /** 쥔 줄을 보낼 줄로 옮깁니다(앞에 크기 줄을 붙여 재생이 첫 장부터 그려지게) */
    private fun releaseHold() {
        if (hold.isEmpty()) return
        val shot = hold.firstOrNull { it.optInt("type") == 2 }
        val frame = shot?.optJSONObject("data")?.optJSONArray("wireframes")?.optJSONObject(0)
        if (frame != null) pending.add(JSONObject().put("type", 4).put("timestamp", hold[0].getLong("timestamp"))
            .put("data", JSONObject().put("width", frame.optInt("width")).put("height", frame.optInt("height")).put("href", shot.optString("href"))))
        hold.filter { it.optInt("type") != 4 }.forEach { pending.add(it) }
        hold.clear()
    }

    /** 보낼 줄이나 쥔 줄에 더합니다(work 스레드). 쥔 줄은 마지막 30초와 그 앞의 마지막 한 장만 둡니다(Sentry 「오류가 난 방문만」 버퍼와 같은 방식). */
    private fun add(events: List<JSONObject>, t: Long) {
        val c = cfg
        if (c.known && (c.mode != "error" || troubled)) { pending.addAll(events); return }
        hold.addAll(events)
        val idx = hold.indexOfFirst { it.optLong("timestamp") >= t - 30_000 }
        if (idx > 0) {
            val lastShot = hold.subList(0, idx).lastOrNull { it.optInt("type") == 2 }
            repeat(idx) { hold.removeAt(0) }
            if (lastShot != null) hold.add(0, lastShot)
        }
    }

    // ── 가림 ──

    private val idNames = HashMap<Int, String?>()   // 뷰 id → 이름(화면 스레드에서만) — 매초 다시 찾지 않게
    private fun labelOf(v: View, set: Set<String>): Boolean {
        if (set.isEmpty()) return false
        (v.tag as? String)?.let { if (it.isNotEmpty() && (it in set || "#$it" in set)) return true }
        v.contentDescription?.toString()?.let { if (it.isNotEmpty() && (it in set || "#$it" in set)) return true }
        if (v.id != View.NO_ID) {
            val name = idNames.getOrPut(v.id) { runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull() }
            if (name != null && (name in set || "#$name" in set)) return true
        }
        return false
    }

    private fun isSecret(v: View, c: Remote): Boolean {
        if (v in hidden || labelOf(v, c.hide)) return true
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

    /** 클래스 이름이 목록의 것이거나 그 자식인가(라이브러리를 따로 넣지 않아도 이름으로 압니다) */
    private fun kindOf(v: View, names: Set<String>): Boolean {
        var k: Class<*>? = v.javaClass
        while (k != null && k != View::class.java) { if (k.name in names) return true; k = k.superclass }
        return false
    }
    private val WEB = setOf("android.webkit.WebView", "org.mozilla.geckoview.GeckoView")
    /** 엄격에서 통째로 칠하는 Compose 화면(Compose 글자는 뷰가 아니라 따로 못 찾습니다) */
    private val COMPOSE = setOf("androidx.compose.ui.platform.AndroidComposeView")

    /** 칠할 자리(창 안 화소) */
    private fun maskRects(root: View, c: Remote): List<IntArray> {
        val out = mutableListOf<IntArray>()
        val stack = ArrayDeque<Triple<View, Boolean, Boolean>>().apply { add(Triple(root, false, false)) }   // 둘째: 앱 코드 show(그 안 모두) · 셋째: 거기에 운영 화면 「보일 곳」(글자만 — 원격 설정은 가림을 더하기만)
        val at = IntArray(2)
        val webMask = maskWebViews
        val rect = { v: View -> v.getLocationInWindow(at); out.add(intArrayOf(at[0], at[1], at[0] + v.width, at[1] + v.height)) }
        while (stack.isNotEmpty()) {
            val (v, open, textOpen) = stack.removeLast()
            if (v.visibility != View.VISIBLE || v.alpha < 0.01f) continue
            if (isSecret(v, c)) { rect(v); continue }
            val opened = open || v in shown
            val textOpened = opened || textOpen || labelOf(v, c.show)
            if (webMask && !opened && kindOf(v, WEB)) { rect(v); continue }
            if (c.strict && !textOpened && (v is TextView || kindOf(v, COMPOSE))) { rect(v); continue }
            if (v is ViewGroup) for (i in 0 until v.childCount) stack.add(Triple(v.getChildAt(i), opened, textOpened))
        }
        return out
    }

    // ── 찍기 ──

    /** 화면 스레드에서 한 장 */
    private fun capture() {
        val c = cfg
        // 설정을 아직 모르면(지난 실행에 받은 값도 없는 첫 실행) 받을 때까지 찍지 않습니다 — 엄격·가릴 이름표·녹화하지 않을 화면을 모른 채 찍지 않게(PostHog와 같음)
        if (stopped || userStopped || !c.known || !c.on) return
        if (skipVisit) { work.post { roll() }; return }   // 「일부만」에서 빠진 방문: 방문이 바뀌었으면 다시 셉니다
        val activity = current.get() ?: return
        val window = activity.window ?: return
        val root = window.decorView
        if (root.width == 0 || root.height == 0) return
        val name = screenName
        if (offPage(name, c.pages)) { wasOffPage = true; return }   // 녹화하지 않을 화면: 찍지 않습니다
        val fresh = wasOffPage
        wasOffPage = false
        val density = root.resources.displayMetrics.density
        val w = (root.width / density).toInt().coerceAtLeast(1)   // 1dp = 1화소(선례와 같게)
        val h = (root.height / density).toInt().coerceAtLeast(1)
        val masks = maskRects(root, c)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val t = System.currentTimeMillis()
        val done = { ok: Boolean ->
            if (ok) {
                val canvas = Canvas(bitmap)
                for (r in masks) canvas.drawRect(r[0] / density, r[1] / density, r[2] / density, r[3] / density, black)
                work.post { encode(bitmap, w, h, t, name, fresh) }
            } else bitmap.recycle()
        }
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                PixelCopy.request(window, bitmap, { result -> done(result == PixelCopy.SUCCESS) }, main)
            } catch (e: IllegalArgumentException) { done(false) }
        } else {
            val canvas = Canvas(bitmap)
            canvas.scale(1f / density, 1f / density)
            root.draw(canvas)
            done(true)
        }
    }

    private fun encode(bitmap: Bitmap, w: Int, h: Int, t: Long, name: String, fresh: Boolean) {
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
        bitmap.recycle()
        roll()
        val c = cfg
        if ((c.known && !c.on) || userStopped || sampledOut(c, visitId)) return
        if (fresh) lastJpeg = ByteArray(0)
        if (bytes.contentEquals(lastJpeg) && w == lastW && h == lastH) return   // 화면이 안 바뀌었습니다
        val out = mutableListOf<JSONObject>()
        if (w != lastW || h != lastH) out.add(JSONObject().put("type", 4).put("timestamp", t).put("data", JSONObject().put("width", w).put("height", h).put("href", name)))
        lastJpeg = bytes; lastW = w; lastH = h
        val shot = JSONObject().put("id", 1).put("x", 0).put("y", 0).put("width", w).put("height", h).put("type", "screenshot")
            .put("base64", "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP))
        out.add(JSONObject().put("type", 2).put("timestamp", t).put("href", name).put("data", JSONObject().put("wireframes", JSONArray().put(shot))))
        add(out, t)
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
                val c = cfg
                if (type != 0 && !userStopped && !skipVisit && c.known && c.on && !offPage(screenName, c.pages)) {
                    val x = e.x / density; val y = e.y / density; val t = System.currentTimeMillis()
                    work.post { roll(); add(listOf(JSONObject().put("type", 3).put("timestamp", t).put("data", JSONObject().put("source", 2).put("type", type).put("id", 0).put("x", x).put("y", y))), t) }
                }
            }
            if (args == null) method.invoke(inner) else method.invoke(inner, *args)
        } as Window.Callback
    }

    /** 쌓인 장을 보냅니다(work 스레드). */
    private fun flushNow() {
        if (stopped || pending.isEmpty()) return
        val events = JSONArray(pending.map { e -> JSONObject(e.toString()).also { it.remove("href") } })
        pending.clear()
        post(events, seq++, visitId)   // 조각 순번: 같은 순번을 다시 보내도 한 번만 저장됩니다
    }

    /** 방문이 바뀌었으면(로그아웃) 쌓인 장은 앞 방문으로 보내고, 새 방문은 순번 0·첫 장부터 다시 찍습니다(work 스레드). */
    private fun roll() {
        val now = visit().second
        if (now == visitId) return
        if (pending.isNotEmpty() && visitId.isNotEmpty()) post(JSONArray(pending.map { e -> JSONObject(e.toString()).also { it.remove("href") } }), seq, visitId)
        pending.clear()
        hold.clear()
        seq = 0
        troubled = false
        lastJpeg = ByteArray(0); lastW = 0; lastH = 0
        visitId = now
        skipVisit = sampledOut(cfg, now)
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
            401, 403 -> { stopped = true; running = false; pending.clear(); hold.clear() }   // 모르는 설치키·꺼진 서비스: 더 보내도 같습니다
            402 -> { fullVisit = session; if (visitId == session) pending.clear() }  // 이달 녹화 상한: 이 방문 동안은 녹화를 보내지 않습니다(다음 방문은 다시 해 봅니다)
            in 200..299, 400, 413 -> Unit                                      // 받았거나, 이 조각은 받을 수 없어서 버립니다
            else -> work.postDelayed({ if (!stopped) post(events, q, session) }, 10_000) // 인터넷 없음·408·429·5xx: 같은 방문·같은 순번으로 다시
        }
    }
}
