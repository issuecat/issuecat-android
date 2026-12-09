// Issuecat 문의 창 — Gradle 패키지 com.issuecat:issuecat-android로 넣고 한 줄로 엽니다. (Android 7.0+/API 24+, 의존성 없음 — androidx 없이도 됩니다)
//
//   Issuecat.configure(this, installKey = "INSTALL_KEY")   // Application.onCreate 또는 첫 Activity에서 한 번
//   Issuecat.open(activity)                                // 「문의하기」 단추에서
//
// 흔들어 신고(기본 켬): 휴대폰을 흔들면 앞에 있는 화면(Activity) 아래에 작은 시트가 먼저 뜹니다(스레드 Threads 앱 방식) — 제목·짧은 설명·「문제 신고하기」 단추·「흔들어서 문제 신고」 스위치.
//   단추를 눌러야 신고 창(open(kind = "report"))이 흔든 순간의 화면 그림을 싣고 열립니다. 스위치를 끄면 이 기기에 저장해 앱을 다시 켜도 흔들어도 안 뜹니다(Issuecat.shakeToReport).
//   가속도 센서로 받고(권한 없음), 화면이 앞에 있을 때만 센서를 켭니다. 앱 전체에서 끄려면 configure(…, shake = false).
//
// 화면(첫 화면·문의하기·문제 신고하기, 서비스 이름·색, 지난 문의, 답장)은 Issuecat이 웹에서 그대로 줍니다 — 운영 화면에서 바꾸면 앱을 다시 내지 않아도 바뀝니다.
// 이 파일은 그 화면을 화면 전체 웹뷰로 띄우고, 앱 화면 그림·대화 열쇠·안 읽은 답 수·푸시 토큰·망이 끊겨 못 보낸 문의만 주고받습니다.
// 사진 붙이기: 화면의 클립 단추를 누르면 이 파일이 안드로이드 사진 고르기 창을 띄웁니다(한 번에 10장까지) — 앱이 따로 할 일·권한·FileProvider는 없습니다.
//   카메라 줄은 내지 않습니다: 매니페스트에 CAMERA를 적고 아직 허락받지 않은 앱이 카메라를 띄우면 SecurityException으로 죽기 때문입니다(카메라 앱으로 찍은 사진은 고르기 창에서 고릅니다).
// 앱 매니페스트에 <uses-permission android:name="android.permission.INTERNET"/>가 있어야 합니다.
// 넣는 곳: app/src/main/java/com/issuecat/Issuecat.kt (패키지 com.issuecat — 쓰는 파일에서 import com.issuecat.Issuecat)
// 받는 곳: https://issuecat.com/sdk/Issuecat.kt · 안내: https://issuecat.com/install/mobile/android.md
// 보낼 곳: configure에 baseURL을 빼면 Issuecat 운영 주소(https://issuecat.com)로 보냅니다 — 시험 서버·자기 서버를 쓰면 baseURL을 꼭 적으세요(위 주소들도 운영 주소 기준).
// 이용 기록(IssuecatUsage.kt)도 넣었다면 Issuecat.identify·Issuecat.reset 한 번으로 그쪽도 같이 바뀝니다.
// 옛 이름 Cuelen(패키지 net.hiniki.cuelen): 이미 붙은 앱은 옛 주소 /sdk/Cuelen.kt로 다시 받으면 앱의 Cuelen.… 코드를 고치지 않아도 그대로 돕니다(맨 아래 「옛 코드 호환」).
// 이 파일로 바꿀 때 옛 파일(Cuelen.kt)은 지워요 — 같이 두면 문의 창이 둘이 돼 저장한 대화·로그인이 갈라져요.
// 푸시 토큰은 이 기기에 저장해 앱을 다시 켜도 새 문의에 겁니다 — registerPush는 토큰을 받을 때(onNewToken·앱을 켤 때 getToken) 부르면 됩니다.
package com.issuecat

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

object Issuecat {
    const val VERSION = "1.5.3"

    private val main = Handler(Looper.getMainLooper())
    private lateinit var appContext: Context
    private var installKey = ""
    private var baseURL = "https://issuecat.com"
    private var appLabel: String? = null
    private var user: JSONObject? = null
    private var extraContext: Map<String, String> = emptyMap()
    private var unreadCallback: ((Int) -> Unit)? = null
    private var pushReadyCallback: ((Boolean) -> Unit)? = null
    private var warnedNotReady = false
    private var pushToken: Pair<String, String>? = null
    private var screen: Screen? = null
    private var started = 0
    private var capture = true
    private var test = false
    private var accent: String? = null
    private var accentDark: String? = null
    private var locale: String? = null
    private var shake = true
    private var shakeOffHint: String? = null
    /** 흔들면 뜨는 아래 시트(하나만) */
    private var sheet: Dialog? = null
    /** 앞에 있는 화면 — 흔들림 센서는 이 화면이 앞에 있을 때만 켠다 */
    private var shakeHost: Activity? = null
    private var shakeOn = false

    // ---- 공개 API

    /** 설치키와 주소. 앱이 켜질 때 한 번. app은 운영 화면 「받은 곳」에 보일 앱 이름표(없으면 패키지 이름).
     *  capture = false면 문의에 앱 화면 그림을 싣지 않고 화면의 「지금 화면」 줄도 감춥니다(자기 창이 없는 앱 등). 사진 붙이기는 그대로.
     *  test = true면 이 앱이 보내는 문의가 신고함에 「시험」으로 들어갑니다 — 운영자 알림·손님 숫자에 안 섞입니다. 설치를 확인하는 동안만 켜고 내놓을 판에서는 뺍니다(예: BuildConfig.DEBUG).
     *  이용 기록(IssuecatUsage.kt)도 넣었다면 그쪽 행동·녹화도 같이 시험 기록으로 갑니다(check의 test).
     *  accent: 문의 창 강조색(앱 색, 예 "#0b6ef6"). accentDark: 어두운 화면에서만 쓸 색. 안 주면 운영 화면 서비스 설정의 색입니다.
     *  locale: 창의 말("ko"·"en"). 안 주면 앱이 지금 쓰는 말(여는 Activity의 로캘 — 앱별 언어 설정도 따릅니다).
     *  shake: 흔들어 신고(기본 true) — 휴대폰을 흔들면 아래 시트가 뜨고, 그 안의 「문제 신고하기」로 신고 창이 열립니다. false면 흔들어도 아무것도 안 뜹니다(open은 그대로).
     *    시트의 「흔들어서 문제 신고」 스위치는 앱을 쓰는 사람이 이 기기에서만 끄는 것입니다(Issuecat.shakeToReport) — 앱 설정 화면에 같은 스위치를 둘 수 있습니다.
     *  shakeOffHint: 그 스위치를 끌 때 시트에 보일 한 줄 — 앱에서 신고하는 다른 길을 적습니다(예: "설정 › 고객센터 › 문제 신고에서 알릴 수 있어요").
     *    안 주면 「이제 흔들어도 이 창이 뜨지 않아요. 문제는 앱의 문의하기에서도 신고할 수 있어요.」(영어 화면은 영어로) */
    @JvmStatic
    @JvmOverloads
    fun configure(context: Context, installKey: String, baseURL: String = "https://issuecat.com", app: String? = null, capture: Boolean = true, test: Boolean = false, accent: String? = null, accentDark: String? = null, locale: String? = null, shake: Boolean = true, shakeOffHint: String? = null) {
        val first = !this::appContext.isInitialized
        appContext = context.applicationContext
        this.installKey = installKey
        this.baseURL = baseURL.trimEnd('/')
        appLabel = app ?: appContext.packageName
        this.capture = capture
        this.test = test
        this.accent = accent
        this.accentDark = accentDark
        this.locale = locale
        this.shake = shake
        this.shakeOffHint = shakeOffHint
        if (shake) shakeHost?.let { startShake() } else stopShake()
        // 이용 기록(IssuecatUsage.kt)에 시험 표시를 알린다 — 이 실행의 pid와 함께(지난 실행 값은 그쪽이 안 집는다)
        appContext.getSharedPreferences(IssuecatOld.USER_PREFS, Context.MODE_PRIVATE).edit()
            .putString("test", JSONObject().put("on", test).put("pid", Process.myPid()).toString()).apply()
        if (first) watchForeground(appContext as Application)
        val early = pushToken
        if (early != null) {
            // configure 전에 받은 토큰(onNewToken이 먼저 옴): 저장하고 저장된 대화에 건다
            savePushToken(early)
            allThreads().forEach { attachPush(it.first, it.second) }
        } else {
            // 지난 실행에 받은 토큰 — 다시 켠 뒤 보낸 문의에도 걸리게
            val saved = prefs().getString("push.token", null)
            if (!saved.isNullOrEmpty()) pushToken = saved to (prefs().getString("push.platform", null) ?: "fcm")
        }
        if (first && user != null) { announceUser(); carryAnon(); syncPerson() }   // configure 전에 identify한 사람
        flushOutbox()
    }

    /** 손님 정보(선택) — 운영 화면 「신고자」에 보입니다. 로그아웃은 reset().
     *  대화 열쇠는 사람마다 따로 둡니다 — reset을 못 부른 채(세션 만료 등) 다른 사람이 identify돼도 그 사람 것만 보입니다.
     *  로그인 전에 보낸 문의는 identify한 사람의 것으로 이어집니다(지난 문의·새 답 수·운영 화면 신고자).
     *  hash(선택): 내 서버가 서비스 비밀 키로 만든 확인 값(HMAC-SHA256(id)의 16진수). 주면 그 사람이 다른 기기(웹·다른 폰·데스크톱)에서 보낸 문의도
     *  이 기기의 지난 문의·새 답 수에 이어집니다. 비밀 키는 앱에 넣지 않습니다 — 로그인할 때 내 서버에서 받은 값을 그대로 넘깁니다. */
    /*  avatar(선택): 회원 사진 주소(https). 운영 화면 얼굴 자리에 그 사진이 보입니다 — 없으면 이름 머리글자. company(선택): 회사 이름 — 고객 정보 칸에 「회사」로. */
    @JvmStatic
    @JvmOverloads
    fun identify(id: String, name: String? = null, email: String? = null, hash: String? = null, avatar: String? = null, company: String? = null) {
        val changed = user?.optString("id") != id
        user = JSONObject().put("id", id).apply { name?.let { put("name", it) }; email?.let { put("email", it) }; hash?.let { put("hash", it) }; avatar?.let { put("avatar", it) }; company?.let { put("company", it) } }
        announceUser()
        if (!this::appContext.isInitialized) return   // configure에서 옮기고 알린다
        carryAnon()
        syncPerson()
        val saved = JSONArray().apply { allThreads().forEach { put(JSONObject().put("reportId", it.first).put("threadKey", it.second)) } }
        screen?.send(JSONObject().put("type", "config").put("user", user).put("context", contextJSON()).put("threads", saved))
        if (changed) refreshUnread()
    }

    /**
     * 이용 기록(IssuecatUsage.kt)에 지금 로그인 상태를 알린다 — SharedPreferences IssuecatOld.USER_PREFS의 "user"(JSON, 이 실행의 pid 포함)를 쓰고,
     * IssuecatUsage.kt가 그 바뀜을 듣는다. 두 파일이 서로를 몰라도(하나만 넣어도) 컴파일되고, R8이 이름을 바꿔도 깨지지 않는다.
     * 같은 사람·이미 로그아웃이면 그쪽이 건너뛴다. configure 전이면 configure 때 알린다.
     */
    private fun announceUser() {
        if (!this::appContext.isInitialized) return
        val sp = appContext.getSharedPreferences(IssuecatOld.USER_PREFS, Context.MODE_PRIVATE).edit()
        val u = user
        // 확인 값(hash)은 이용 기록 쪽에 넘기지 않는다 — 문의 창만 쓴다
        if (u == null) sp.remove("user") else sp.putString("user", JSONObject(u.toString()).apply { remove("hash") }.put("pid", Process.myPid()).toString())
        sp.apply()
    }

    /**
     * 지금 보이는 앱 화면 이름(선택, 예 "/settings"·"결제") — 신고에 「앱 화면」으로 붙습니다(Sentry setCurrentScreen과 같은 자리).
     * 안 불러도 됩니다: 신고 창을 여는 화면(Activity) 이름을 SDK가 저절로 붙입니다. 화면 하나에 여러 쪽을 그리는 앱(Compose 등)은 쪽이 바뀔 때 부릅니다.
     * 이용 기록(IssuecatUsage.kt)의 screen(…)을 부르는 앱은 그 이름이 저절로 여기로 옵니다. null이면 다시 저절로 잡습니다.
     */
    @JvmStatic
    fun setScreen(name: String?) {
        if (!::appContext.isInitialized) return
        val sp = appContext.getSharedPreferences(IssuecatOld.USER_PREFS, Context.MODE_PRIVATE).edit()
        val n = name?.trim()?.take(200)
        if (n.isNullOrEmpty()) sp.remove("screen") else sp.putString("screen", JSONObject().put("name", n).put("pid", Process.myPid()).toString())
        sp.apply()
    }

    /** 앱이 알린 화면 이름(setScreen·이용 기록의 screen — 나누는 자리의 "screen", 이 실행 것만), 없으면 그 화면(Activity)의 이름 */
    private fun screenName(activity: Activity?): String? {
        val given = runCatching {
            appContext.getSharedPreferences(IssuecatOld.USER_PREFS, Context.MODE_PRIVATE).getString("screen", null)?.let { JSONObject(it) }
        }.getOrNull()
        if (given != null && given.optInt("pid") == Process.myPid() && given.optString("name").isNotEmpty()) return given.getString("name")
        return activity?.javaClass?.simpleName?.takeIf { it.isNotEmpty() }
    }

    /** 신고에 같이 실을 앱 정보(선택) — 앱 판·OS·기기·언어·앱 화면은 SDK가 넣습니다. */
    @JvmStatic
    fun setContext(context: Map<String, String>) {
        extraContext = context
        screen?.send(JSONObject().put("type", "config").put("context", contextJSON()))
    }

    /**
     * 문의 창을 엽니다. thread: 답 알림을 눌렀을 때 그 신고 번호(푸시의 threadId)를 주면 그 대화가 바로 열립니다.
     * kind: "inquiry"(문의하기 — 운영자와 대화) · "report"(문제 신고하기 — 지금 화면부터)를 주면 그 갈래로 바로 엽니다 — Issuecat.open(activity, kind = "report").
     * 운영자가 꺼 둔 갈래를 부르면 켜진 갈래로 열립니다. 안 주면 첫 화면(손님이 고름).
     * view = "threads"면 지난 문의부터(앱 메뉴 「내 문의」 — 지난 문의가 없으면 첫 화면). 창이 이미 열려 있으면(빠르게 두 번 눌러도 창은 하나) 그 자리로 옮깁니다.
     */
    @JvmStatic
    @JvmOverloads
    fun open(activity: Activity, thread: String? = null, kind: String? = null, view: String? = null) {
        main.post { openOnMain(activity, thread, kind, view) }
    }

    /** 흔들어 신고를 이 기기에서 켜 둘지(기본 true) — 앱을 쓰는 사람이 흔들면 뜨는 시트의 스위치로 바꾸는 값이고, 기기에 저장돼 앱을 다시 켜도 그대로입니다.
     *  앱 설정 화면에 「흔들어서 문제 신고」 스위치를 두려면 configure 뒤에 이 값을 읽고 씁니다. configure(shake = false)면 이 값과 상관없이 흔들어도 안 뜹니다. */
    @JvmStatic
    var shakeToReport: Boolean
        get() = !this::appContext.isInitialized || !prefs().getBoolean(SHAKE_OFF, false)
        set(on) {
            if (!this::appContext.isInitialized) return
            prefs().edit().putBoolean(SHAKE_OFF, !on).apply()
            if (on) startShake() else stopShake()
        }

    /** 안 읽은 답 수. 창이 열려 있으면 바뀔 때마다, 닫혀 있으면 앱이 앞에 있는 동안 서버에 물어 부릅니다(15초에서 2분까지 점점 느리게, 앞으로 올 때 바로 — 지금 값도 한 번). 메인 스레드에서 부릅니다. */
    @JvmStatic
    fun onUnread(callback: (Int) -> Unit) {
        unreadCallback = callback
        refreshUnread()
    }

    /**
     * 답 푸시 토큰(Firebase면 platform "fcm", APNs면 "apns"). 이 기기에 저장해 두고(앱을 다시 켜도) 보낸 문의마다 겁니다.
     * 운영자가 서비스 설정 「앱 고객에게 푸시」에 그 열쇠를 아직 안 올렸으면 서버가 ready:false로 답합니다(등록은 됨, 푸시는 안 감) —
     * 그때 onPushReady에 false가 오고, 한 번 Logcat(태그 Issuecat)에 경고를 찍습니다.
     */
    @JvmStatic
    @JvmOverloads
    fun registerPush(token: String, platform: String = "fcm") {
        val p = token to platform
        pushToken = p
        if (!this::appContext.isInitialized) return   // configure에서 저장하고 건다
        savePushToken(p)
        allThreads().forEach { attachPush(it.first, it.second) }
    }

    /** (선택) 토큰을 대화에 걸 때마다 서버 답: true = 푸시 준비됨, false = 운영자가 그 종류(fcm·apns)의 푸시 열쇠를 아직 안 올림. 메인 스레드에서 부릅니다. */
    @JvmStatic
    fun onPushReady(callback: (Boolean) -> Unit) {
        pushReadyCallback = callback
    }

    private fun savePushToken(p: Pair<String, String>) {
        prefs().edit().putString("push.token", p.first).putString("push.platform", p.second).apply()
    }

    /** 로그아웃 때: 손님 정보·이 기기의 대화 열쇠·안 읽은 수를 지우고, 푸시 토큰을 이 서비스의 대화에서 뺍니다. */
    @JvmStatic
    fun reset() {
        val who = whoKey()
        synchronized(personLock) { personThreads = emptyList(); personWho = "" }   // 다른 기기에서 받은 열쇠(메모리)
        user = null
        announceUser()
        if (!this::appContext.isInitialized) return
        // 로그아웃하는 사람의 대화 열쇠와 로그인 없이 보낸 것(앞 판과 같이 이 기기에서 지운다)
        prefs().edit().remove(threadsKey(who)).remove(threadsKey()).apply()
        pushToken?.let { p -> post("/v1/ingest/threads/push/remove", JSONObject().put("installKey", installKey).put("token", p.first)) {} }
        // 화면이 제 저장소(localStorage)에 둔 대화 목록도 지운다 — 남기면 다음 사람에게 보인다
        main.post {
            WebStorage.getInstance().deleteOrigin(Uri.parse(baseURL).let { "${it.scheme}://${it.authority}" })
            screen?.dismiss()
            unreadCallback?.invoke(0)
        }
    }

    /** importThreads에 넘길 대화 하나 — Swift의 (reportId:, threadKey:)와 같은 뜻 */
    data class SavedThread(val reportId: String, val threadKey: String)

    /** 예전에 직접 그린 화면(IssuecatReport 등)으로 받은 대화 열쇠를 넘깁니다 — 「지난 문의」에 이어 보입니다. 쥔 푸시 토큰도 겁니다.
     *  예: Issuecat.importThreads(listOf(Issuecat.SavedThread(reportId = "…", threadKey = "…"))) */
    @JvmStatic
    fun importThreads(threads: List<SavedThread>) {
        threads.reversed().forEach { saveThread(it.reportId, it.threadKey); attachPush(it.reportId, it.threadKey) }
        refreshUnread()
    }

    /** 받은 푸시(FCM data)가 Issuecat 답이면 그 신고 번호 — Issuecat.open(activity, thread)에 줍니다. */
    @JvmStatic
    fun threadId(fromPush: Map<String, String>): String? = if ((fromPush["issuecat"] ?: fromPush[IssuecatOld.PUSH_MARK]) == "reply") fromPush["threadId"] else null

    // ---- 안

    private fun prefs(): SharedPreferences = appContext.getSharedPreferences(IssuecatOld.PREFS, Context.MODE_PRIVATE)

    /** 문의 화면과 주고받는 다리 이름과 메시지 표시 칸 */
    private const val BRIDGE = "IssuecatBridge"
    /** 앱 쓰는 사람이 시트 스위치로 흔들어 신고를 껐는지(저장 자리 PREFS) */
    private const val SHAKE_OFF = "shake.off"
    private const val MARK = "issuecat"
    /** 앱 → 화면: 화면의 window.issuecatReceive로. 없으면(앞 판 화면) 옛 이름 window.Cuelen.receive로 — 있는 것 하나에만 보낸다 */
    private fun receiveJS(json: String) = "(window.issuecatReceive||(window.${IssuecatOld.SCREEN_OBJECT}&&window.${IssuecatOld.SCREEN_OBJECT}.receive)||function(){})($json)"
    /** 대화 열쇠 자리: 로그인한 사람마다 따로(아이디 해시), 로그인 없이 쓰는 앱은 설치키 하나("") */
    private fun whoKey(): String {
        val id = user?.optString("id")?.takeIf { it.isNotEmpty() } ?: return ""
        val d = MessageDigest.getInstance("SHA-256").digest("$installKey:$id".toByteArray())
        return "u-" + d.take(8).joinToString("") { "%02x".format(it) }
    }
    private fun threadsKey(who: String = "") = if (who.isEmpty()) "threads.$installKey" else "threads.$installKey.$who"

    /** 로그인하면 이 기기의 익명 대화를 그 사람에게(Intercom 리드 → 사용자·Chatwoot setUser처럼): 로그인 없이 보낸 대화(threads.<설치키>)를
     *  그 사람 자리로 옮기고 익명 자리는 비운다 — 한 번 사람에게 간 대화는 익명 자리로 돌아가지 않아 로그아웃 뒤·다음 사람에게는 안 보인다.
     *  앞 판(사람 구분 없이 threads.<설치키> 하나)이 남긴 목록도 이 길로 처음 identify하는 사람(앱이 되살린 로그인)에게 간다.
     *  서버에도 「이 대화들은 이 사람」을 알린다(운영 화면 신고자) — 못 알렸으면 claim.<자리> 표시를 남겨 다음 identify 때 다시.
     *  identify를 안 쓰는 앱은 threads.<설치키>를 지금처럼 이 기기의 목록으로 쓴다. */
    private fun carryAnon() {
        val u = user ?: return
        if (installKey.isEmpty()) return
        val who = whoKey()
        val pending = "claim.$installKey.$who"
        val anon = threads("")
        if (anon.isNotEmpty()) {
            anon.reversed().forEach { saveThread(it.first, it.second, who) }
            // 그 사람 자리에서 다 읽힐 때만 익명 자리를 비운다 — 못 썼으면 그대로 두고 다음 identify 때 다시
            val have = threads(who).map { it.first }.toSet()
            if (!anon.all { it.first in have }) return
            prefs().edit().remove(threadsKey()).putBoolean(pending, true).apply()
        }
        if (!prefs().getBoolean(pending, false)) return
        val list = JSONArray().apply { threads(who).take(50).forEach { put(JSONObject().put("reportId", it.first).put("threadKey", it.second)) } }
        post("/v1/ingest/threads/claim", JSONObject().put("installKey", installKey).put("user", u).put("threads", list)) { r ->
            if (r?.optBoolean("ok") == true) prefs().edit().remove(pending).apply()
        }
    }

    /** 기기 사이 잇기: identify에 확인 값(hash)이 있으면 그 사람의 모든 문의(다른 기기에서 보낸 것 포함)를 받아 이 기기 목록에 더한다.
     *  이 기기가 쥔 대화는 그 사람에게 이어 다른 기기에서도 보이게 한다. 확인 값이 틀리면(401) 아무것도 안 바뀐다 — 이 기기 목록만. */
    private fun syncPerson() {
        val u = user ?: return
        val hash = u.optString("hash").takeIf { it.isNotEmpty() } ?: return
        if (installKey.isEmpty()) return
        val who = whoKey()
        val mine = JSONArray().apply { threads(who).take(50).forEach { put(JSONObject().put("reportId", it.first).put("threadKey", it.second)) } }
        val body = JSONObject().put("installKey", installKey).put("user", JSONObject().put("id", u.optString("id")).put("hash", hash)).put("threads", mine)
        post("/v1/ingest/threads/mine", body) { r ->
            val list = r?.optJSONArray("threads") ?: return@post
            if (who != whoKey()) return@post   // 그사이 사람이 바뀌었으면 버린다
            var added = false
            for (i in list.length() - 1 downTo 0) {
                val o = list.optJSONObject(i) ?: continue
                val id = o.optString("reportId"); val key = o.optString("threadKey")
                if (id.isEmpty() || key.isEmpty()) continue
                if (rememberPerson(id, key, who)) { attachPush(id, key); added = true }
            }
            if (added) refreshUnread()
        }
    }

    /** 다른 기기에서 보낸 대화(확인 값으로 서버가 다시 만들어 준 열쇠)는 메모리에만 — SharedPreferences에 남기지 않고 앱이 켜질 때·앞에 올 때 다시 받는다 */
    private val personLock = Any()
    private var personThreads: List<Pair<String, String>> = emptyList()
    private var personWho = ""
    /** 받은 대화를 메모리에 더한다(열쇠가 바뀌었으면 새 값으로) — 새로 더한 것만 true */
    private fun rememberPerson(reportId: String, threadKey: String, who: String = whoKey()): Boolean = synchronized(personLock) {
        if (personWho != who) { personThreads = emptyList(); personWho = who }
        if (threads(who).any { it.first == reportId }) return@synchronized false
        val i = personThreads.indexOfFirst { it.first == reportId }
        if (i >= 0) {
            if (personThreads[i].second != threadKey) personThreads = personThreads.toMutableList().also { it[i] = reportId to threadKey }
            return@synchronized false
        }
        personThreads = personThreads + (reportId to threadKey)
        true
    }
    /** 이 기기에서 보낸 대화(저장) + 받은 대화(메모리) */
    private fun allThreads(): List<Pair<String, String>> {
        val who = whoKey()
        val own = threads(who)
        val extra = synchronized(personLock) { if (personWho == who) personThreads else emptyList() }
        if (extra.isEmpty()) return own
        val ids = own.map { it.first }.toSet()
        return own + extra.filter { it.first !in ids }
    }

    /** 대화 열쇠: SharedPreferences — 앱을 지우면 사라집니다(안드로이드 자동 백업이 켜진 앱은 다시 깔 때 되살아날 수 있음). 지금 사람 것만. */
    private fun threads(who: String = whoKey()): List<Pair<String, String>> {
        val arr = runCatching { JSONArray(prefs().getString(threadsKey(who), "[]")) }.getOrElse { JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            o.optString("reportId").takeIf { it.isNotEmpty() }?.let { it to o.optString("threadKey") }
        }
    }

    private fun saveThread(reportId: String, threadKey: String, who: String = whoKey()) {
        val list = listOf(reportId to threadKey) + threads(who).filter { it.first != reportId }
        val arr = JSONArray()
        list.take(200).forEach { arr.put(JSONObject().put("reportId", it.first).put("threadKey", it.second)) }
        prefs().edit().putString(threadsKey(who), arr.toString()).apply()
    }

    /** activity: 신고 창을 여는(연) 화면 — 「앱 화면」을 저절로 잡을 때 쓴다 */
    private fun contextJSON(activity: Activity? = screen?.owner ?: shakeHost): JSONObject {
        val c = JSONObject()
        runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName }.getOrNull()?.let { c.put("appVersion", it) }
        c.put("os", "Android ${Build.VERSION.RELEASE}")
        c.put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        // 앱의 말(Sentry device.locale과 같은 자리) — 앱별 언어 설정을 따르는 그 화면의 로캘. 상담창(WebView)의 말이 아니라 이 값을 운영 화면이 먼저 보인다
        (activity?.resources?.configuration?.locales?.get(0) ?: java.util.Locale.getDefault()).toLanguageTag().let { c.put("locale", it) }
        // 신고 직전 앱 화면: 앱이 알린 이름, 없으면 그 Activity 이름(Sentry app.view_names·Instabug Current View와 같은 순서)
        screenName(activity)?.let { c.put("screen", it) }
        extraContext.forEach { (k, v) -> c.put(k, v) }
        return c
    }

    private fun cfg(thread: String?, kind: String? = null): JSONObject {
        val o = JSONObject().put("v", 1).put("sdk", "kotlin/$VERSION").put("context", contextJSON())
        appLabel?.let { o.put("app", it) }
        if (!capture) o.put("capture", false)
        o.put("multi", true)   // 여러 장 고르기 결과(ClipData)를 이 파일이 읽는다 — 화면이 파일 입력에 multiple을 준다
        if (test) o.put("test", true)
        user?.let { o.put("user", it) }
        val saved = allThreads()
        if (saved.isNotEmpty()) o.put("threads", JSONArray().apply { saved.forEach { put(JSONObject().put("reportId", it.first).put("threadKey", it.second)) } })
        thread?.let { o.put("thread", it) }
        kind?.let { o.put("kind", it) }
        // 앱 색: 한 색이면 글 하나(두 판 같은 색), 어두운 색이 있으면 { light, dark }
        val d = accentDark
        if (d != null) o.put("accent", JSONObject().put("dark", d).apply { accent?.let { put("light", it) } })
        else accent?.let { o.put("accent", it) }
        return o
    }

    /** preShot: 흔든 순간 찍어 둔 앱 화면(시트가 덮기 전) — 없으면 지금 화면을 찍는다 */
    private fun openOnMain(activity: Activity, thread: String?, kind: String?, view: String? = null, preShot: String? = null) {
        check(installKey.isNotEmpty()) { "Issuecat.configure(context, installKey)를 먼저 부르세요" }
        screen?.let { s ->
            // 이미 열려 있으면(빠르게 두 번 눌러도 창은 하나) 그 자리로 옮긴다
            if (thread != null) s.send(JSONObject().put("type", "config").put("threads", cfg(null).optJSONArray("threads") ?: JSONArray()).put("thread", thread))
            else if (kind != null) s.send(JSONObject().put("type", "config").put("kind", kind))
            else if (view != null) s.send(JSONObject().put("type", "config").put("view", view))
            return
        }
        val shot = if (capture) preShot ?: snapshot(activity) else null // 문의 창이 덮기 전의 앱 화면
        val c = cfg(thread, kind).apply {
            put("context", contextJSON(activity))   // 신고 창을 여는 그 화면의 앱 화면·말
            view?.let { put("view", it) }
            // 창의 말: 앱이 정한 값, 없으면 이 Activity의 로캘(휴대폰 언어가 아니라 앱이 지금 돌고 있는 말)
            put("locale", locale ?: activity.resources.configuration.locales.get(0).toLanguageTag())
        }
        val b64 = Base64.encodeToString(c.toString().toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val url = "$baseURL/inquiry?k=${URLEncoder.encode(installKey, "UTF-8")}#cfg=$b64"
        screen = Screen(activity, url, shot).also { it.show() }
    }

    /** 지금 앱 화면 → JPEG base64(긴 변 1600px 안, 품질 70) */
    private fun snapshot(activity: Activity): String? = runCatching {
        val v = activity.window.decorView
        if (v.width == 0 || v.height == 0) return null
        val scale = min(1f, 1600f / max(v.width, v.height))
        val bmp = Bitmap.createBitmap((v.width * scale).toInt(), (v.height * scale).toInt(), Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { scale(scale, scale); v.draw(this) }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 70, out)
        bmp.recycle()
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    private fun handle(m: JSONObject, s: Screen) {
        when (m.optString("type")) {
            "capture-request" -> {
                val r = JSONObject().put("type", "capture").put("id", m.optString("id"))
                if (s.shot != null) r.put("jpeg", s.shot) else r.put("none", true)
                s.send(r)
            }
            "sent" -> {
                val r = m.optString("reportId"); val k = m.optString("threadKey")
                if (r.isNotEmpty() && k.isNotEmpty()) { saveThread(r, k); attachPush(r, k) }
            }
            // 창이 받아 온 대화(다른 기기에서 보낸 것·옛 길의 것) — 쥐어 두면 창이 닫혀 있을 때도 새 답 수에 든다
            // 다른 기기에서 보낸 것(from "person")은 메모리에만, 옛 길의 것은 저장
            "threads" -> m.optJSONArray("threads")?.let { arr ->
                val person = m.optString("from") == "person"
                val have = threads().map { it.first }.toSet()
                for (i in arr.length() - 1 downTo 0) {
                    val o = arr.optJSONObject(i) ?: continue
                    val r = o.optString("reportId"); val k = o.optString("threadKey")
                    if (r.isEmpty() || k.isEmpty()) continue
                    if (person) { if (rememberPerson(r, k)) attachPush(r, k) }
                    else if (r !in have) { saveThread(r, k); attachPush(r, k) }
                }
            }
            "unread" -> if (m.has("count")) unreadCallback?.invoke(m.optInt("count"))
            "close" -> s.dismiss()
            // 망이 끊겨 못 보낸 문의·답장(요청 그대로) — 앱이 앞에 올 때 대신 보낸다
            "queued" -> {
                val id = m.optString("id"); val path = m.optString("path"); val body = m.optString("body")
                // who: 쓴 사람 — 보낸 뒤 받은 대화 열쇠를 그 사람 자리에
                if (id.isNotEmpty() && path.startsWith("/v1/ingest/") && body.isNotEmpty()) outboxSave(outbox().filter { it.optString("id") != id } + JSONObject().put("id", id).put("path", path).put("body", body).put("who", whoKey()))
            }
            "dequeued" -> m.optString("id").takeIf { it.isNotEmpty() }?.let { id -> outboxSave(outbox().filter { it.optString("id") != id }) }
            // 창 아래 Issuecat 표시 등: 문의 창 안에서 넘어가지 않게 바깥 브라우저로
            "open-url" -> Uri.parse(m.optString("url")).takeIf { it.scheme == "https" || it.scheme == "http" }?.let { u ->
                runCatching { s.owner.startActivity(Intent(Intent.ACTION_VIEW, u)) }
            }
        }
    }

    // ---- 두었다 보내기: 화면이 망 문제로 못 보낸 요청을 SharedPreferences에 두고, 앱이 앞에 올 때(창이 닫혀 있으면) 오래된 것부터 보낸다.
    // 같은 신고·답장 번호라 화면이 먼저 보냈어도 서버는 한 번만 받는다. 다시 보내도 안 받는 것(4xx, 408·429 빼고)은 버린다.
    private fun outboxKey() = "outbox.$installKey"
    private fun outbox(): List<JSONObject> {
        val arr = runCatching { JSONArray(prefs().getString(outboxKey(), "[]")) }.getOrElse { JSONArray() }
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }
    private fun outboxSave(list: List<JSONObject>) {
        if (list.isEmpty()) prefs().edit().remove(outboxKey()).apply()
        else prefs().edit().putString(outboxKey(), JSONArray().apply { list.forEach { put(it) } }.toString()).apply()
    }
    private var flushing = false
    private fun flushOutbox() {
        if (flushing || screen != null || installKey.isEmpty() || !this::appContext.isInitialized) return
        val p = outbox().firstOrNull() ?: return
        val id = p.optString("id"); val path = p.optString("path"); val body = p.optString("body")
        val owner = if (p.has("who")) p.optString("who") else whoKey()
        flushing = true
        thread(name = "issuecat") {
            val res = runCatching {
                val c = URL(baseURL + path).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 30000
                c.setRequestProperty("content-type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
                val code = c.responseCode
                val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }
                code to text
            }.getOrNull()
            main.post {
                flushing = false
                val code = res?.first ?: 0
                if (code == 0 || code >= 500 || code == 408 || code == 429) return@post // 망·서버 사정: 다음에 앞에 올 때
                outboxSave(outbox().filter { it.optString("id") != id })
                if (code in 200..299 && path == "/v1/ingest/reports") {
                    val sent = runCatching { JSONObject(body) }.getOrNull()
                    val out = runCatching { JSONObject(res?.second ?: "") }.getOrNull()
                    val r = sent?.optString("reportId").orEmpty()
                    val k = out?.optString("threadKey")?.takeIf { it.isNotEmpty() } ?: sent?.optString("threadKey").orEmpty()
                    if (r.isNotEmpty() && k.isNotEmpty()) { saveThread(r, k, owner); if (owner == whoKey()) attachPush(r, k) }
                }
                flushOutbox()
            }
        }
    }

    private fun attachPush(reportId: String, threadKey: String) {
        val p = pushToken ?: return
        post("/v1/ingest/threads/${Uri.encode(reportId)}/push", JSONObject().put("installKey", installKey).put("threadKey", threadKey).put("provider", p.second).put("token", p.first)) { res ->
            if (res == null || !res.has("ready")) return@post
            val ready = res.optBoolean("ready", true)
            if (!ready && !warnedNotReady) {
                warnedNotReady = true
                Log.w("Issuecat", "푸시 열쇠가 아직 없어요(ready:false) — 토큰은 등록됐지만 답 푸시는 안 가요. 운영자가 「설정」 → 「알림」 탭 → 「앱 고객 푸시」 → 「앱 고객에게 푸시」에 ${if (p.second == "apns") "APNs 키(.p8)" else "FCM 서비스 계정 JSON"}을 올리면 가요.")
            }
            pushReadyCallback?.invoke(ready)
        }
    }

    /**
     * 닫혀 있을 때의 안 읽은 수: 저장한 열쇠로 묻는다. 앱이 앞에 있는 동안은 푸시가 없어도 새 답을 알아채게
     * 15초에서 시작해 바뀐 게 없으면 두 배씩 2분까지 늘려 다시 묻는다(앞으로 올 때·창을 닫을 때·답이 오면 15초로). 뒤로 가면 멈춘다.
     */
    private var pollGap = 15_000L
    private var lastTotal: Int? = null
    private val pollTick = Runnable { refreshUnread(fromTimer = true) }
    private fun refreshUnread(fromTimer: Boolean = false) {
        if (!fromTimer) pollGap = 15_000L
        main.removeCallbacks(pollTick)
        val cb = unreadCallback ?: return
        if (installKey.isEmpty() || screen != null) return
        val saved = allThreads()
        if (saved.isEmpty()) { main.post { cb(0) }; return }
        val list = JSONArray().apply { saved.take(50).forEach { put(JSONObject().put("reportId", it.first).put("threadKey", it.second)) } }
        post("/v1/ingest/threads/unread", JSONObject().put("installKey", installKey).put("threads", list)) { o ->
            val n = if (o != null && o.has("total")) o.optInt("total") else null
            if (n != null) cb(n)
            val was = lastTotal
            if (n != null && was != null && n != was) pollGap = 15_000L else if (fromTimer) pollGap = minOf(pollGap * 2, 120_000L)
            if (n != null) lastTotal = n
            main.removeCallbacks(pollTick)
            if (started > 0 && screen == null && unreadCallback != null) main.postDelayed(pollTick, pollGap)
        }
    }

    private fun post(path: String, body: JSONObject, done: (JSONObject?) -> Unit) {
        thread(name = "issuecat") {
            val res = runCatching {
                val c = URL(baseURL + path).openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 15000
                c.setRequestProperty("content-type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                val text = (if (c.responseCode < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }
                text?.let { JSONObject(it) }
            }.getOrNull()
            main.post { done(res) }
        }
    }

    /** 앱이 앞으로 올 때 안 읽은 수를 묻고(앞에 있는 동안 점점 느리게 다시), 뒤로 가면 멈춘다. */
    private fun watchForeground(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { if (started++ == 0) { refreshUnread(); flushOutbox(); syncPerson() } }
            override fun onActivityStopped(a: Activity) { started = max(0, started - 1); if (started == 0) main.removeCallbacks(pollTick) }
            override fun onActivityResumed(a: Activity) { shakeHost = a; startShake() }
            override fun onActivityPaused(a: Activity) { if (shakeHost === a) { stopShake(); shakeHost = null } }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) { if (screen?.owner === a) screen?.dismiss(); if (sheet?.ownerActivity === a || sheet?.context === a) { sheet?.dismiss(); sheet = null } }
        })
    }

    // ---- 흔들어 신고 감지: Square Seismic ShakeDetector(Apache-2.0, square/seismic 1.0.3 library/src/main/java/com/squareup/seismic/ShakeDetector.java:21-226)를 줄여 옮김.
    // sentry-java 8.67.0 SentryShakeDetector(MIT, 「Adapted from Square's Seismic」)도 같은 값이다. 앞 판은 한 번 튄 값(중력의 2.7배)으로 떠서 내려놓거나 부딪쳐도 떴다 —
    // 이제 0.25~0.5초 동안 표본의 3/4 이상이 13 m/s²(중력 포함, Seismic MEDIUM)를 넘어야 흔들기다(걷기·부딪힘·내려놓기는 안 됨).
    // 고친 곳: 표본 풀 대신 ArrayDeque, 감지 뒤 1초 쉼(앞 판과 같은 1초에 한 번), 화면이 앞에 있을 때만 센서.
    private const val SHAKE_THRESHOLD = 13f
    private const val SHAKE_WINDOW_NS = 500_000_000L
    private const val SHAKE_MIN_SAMPLES = 4
    private val shakeListener = object : SensorEventListener {
        private val samples = ArrayDeque<Pair<Long, Boolean>>()
        private var accelerating = 0
        private var last = 0L
        override fun onSensorChanged(e: SensorEvent) {
            val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
            val acc = x * x + y * y + z * z > SHAKE_THRESHOLD * SHAKE_THRESHOLD
            val t = e.timestamp
            samples.addLast(t to acc)
            if (acc) accelerating++
            // 0.5초보다 오래된 표본은 버리되 4개는 남긴다
            while (samples.size > SHAKE_MIN_SAMPLES && t - samples.first().first > SHAKE_WINDOW_NS) { if (samples.removeFirst().second) accelerating-- }
            val n = samples.size
            if (t - samples.first().first < SHAKE_WINDOW_NS / 2 || accelerating < (n shr 1) + (n shr 2)) return
            samples.clear()
            accelerating = 0
            val now = System.currentTimeMillis()
            if (now - last < 1000) return
            last = now
            val a = shakeHost
            if (a != null) main.post { shook(a) }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    /** 흔들림이 잡혔을 때: 앱이 켜 두었고(shake) 쓰는 사람이 끄지 않았고(shakeToReport) 창·시트가 없으면 아래 시트를 띄운다 */
    private fun shook(a: Activity) {
        if (!shake || !shakeToReport || screen != null || sheet?.isShowing == true || installKey.isEmpty() || a.isFinishing || shakeHost !== a) return
        showShakeSheet(a)
    }

    /** 흔들면 뜨는 아래 시트: 제목·짧은 설명·「문제 신고하기」(눌러야 신고 창)·「흔들어서 문제 신고」 스위치(끄면 이 기기에 저장)·끌 때 다른 길 한 줄.
     *  꼴은 스레드(Threads) 앱의 흔들기 시트. androidx 없이 Dialog 하나 — 아래에 붙고, 밖을 누르거나 뒤로 가기로 닫힌다. */
    private fun showShakeSheet(a: Activity) {
        val shot = if (capture) snapshot(a) else null // 신고에 실을 그림은 흔든 순간의 앱 화면 — 시트가 덮기 전에 찍어 둔다
        val ko = (locale ?: a.resources.configuration.locales.get(0).toLanguageTag()).lowercase().startsWith("ko")
        val dark = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dm = a.resources.displayMetrics
        fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, dm)
        fun px(v: Int) = dp(v.toFloat()).toInt()
        val fg = if (dark) Color.rgb(0xf2, 0xf3, 0xf5) else Color.rgb(0x11, 0x13, 0x18)
        val sub = if (dark) Color.rgb(0xa1, 0xa7, 0xb0) else Color.rgb(0x5f, 0x66, 0x70)
        val bg = if (dark) Color.rgb(0x1f, 0x21, 0x26) else Color.WHITE
        val line = if (dark) Color.rgb(0x33, 0x36, 0x3d) else Color.rgb(0xe6, 0xe8, 0xec)
        // 단추 색: 앱이 준 강조색, 없으면 앱 테마의 colorAccent
        val accentColor = runCatching { Color.parseColor(((if (dark) accentDark ?: accent else accent ?: accentDark) ?: "").trim()) }.getOrNull()
            ?: TypedValue().let { tv -> if (a.theme.resolveAttribute(android.R.attr.colorAccent, tv, true) && tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) tv.data else Color.rgb(0x0b, 0x6e, 0xf6) }

        val dialog = Dialog(a)
        fun text(t: String, sp: Float, color: Int, bold: Boolean = false, center: Boolean = false) = TextView(a).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            if (center) gravity = Gravity.CENTER_HORIZONTAL
            setLineSpacing(0f, 1.2f)
        }
        fun LinearLayout.add(v: View, top: Int, w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, g: Int = Gravity.NO_GRAVITY) =
            addView(v, LinearLayout.LayoutParams(w, h).apply { topMargin = px(top); gravity = g })

        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            val r = dp(20f)
            background = GradientDrawable().apply { setColor(bg); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        }
        val pad = px(24)
        root.setPadding(pad, px(10), pad, pad)
        root.add(View(a).apply { background = GradientDrawable().apply { setColor(line); cornerRadius = dp(3f) } }, 0, px(36), px(5), Gravity.CENTER_HORIZONTAL)
        root.add(text(if (ko) "앱에 문제가 있나요?" else "Something not working?", 20f, fg, bold = true, center = true), 22)
        root.add(text(if (ko) "지금 화면과 함께 알려 주시면 확인해서 고칠게요." else "Tell us with a picture of this screen and we'll look into it.", 14f, sub, center = true), 6)
        val report = text(if (ko) "문제 신고하기" else "Report a problem", 16f, Color.WHITE, bold = true, center = true).apply {
            gravity = Gravity.CENTER
            val shape = GradientDrawable().apply { setColor(accentColor); cornerRadius = dp(14f) }
            background = RippleDrawable(ColorStateList.valueOf(0x33ffffff), shape, null)
            isClickable = true
            isFocusable = true
            contentDescription = text
            setOnClickListener {
                dialog.dismiss()
                openOnMain(a, null, "report", preShot = shot)
            }
        }
        root.add(report, 20, h = px(52))
        // 스레드 시트의 「악용·스팸 신고는 여기 아님」 줄 자리: 이 창은 문제 신고, 궁금한 점·요청은 문의하기(Issuecat은 두 갈래를 나눈다)
        val ask = text(if (ko) "궁금한 점이나 요청은 문의하기로 ›" else "Questions or requests? Contact us ›", 13f, sub, center = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dialog.dismiss()
                openOnMain(a, null, "inquiry", preShot = shot)
            }
        }
        root.add(ask, 4, h = px(40))
        root.add(View(a).apply { setBackgroundColor(line) }, 12, h = max(1, px(1) / 2))
        val hint = text(shakeOffHint ?: if (ko) "이제 흔들어도 이 창이 뜨지 않아요. 문제는 앱의 문의하기에서도 신고할 수 있어요." else "Shaking won't open this anymore. You can still report a problem from the app's contact menu.", 13f, sub)
        val label = if (ko) "흔들어서 문제 신고" else "Shake phone to report a problem"
        val toggle = Switch(a).apply {
            isChecked = shakeToReport
            contentDescription = label
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accentColor, if (dark) Color.rgb(0xc8, 0xcc, 0xd2) else Color.WHITE))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accentColor, sub))
            setOnCheckedChangeListener { _, on ->
                shakeToReport = on
                hint.visibility = if (on) View.GONE else View.VISIBLE
            }
        }
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(text(label, 16f, fg), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(toggle)
            setOnClickListener { toggle.toggle() }
        }
        root.add(row, 14, h = px(48))
        hint.visibility = if (toggle.isChecked) View.GONE else View.VISIBLE
        root.add(hint, 2)
        // 아래 시스템 막대(제스처·단추)만큼 안쪽으로 — 막대가 창을 덮는 판(안드로이드 15 화면 끝까지)에서도 단추가 가리지 않게
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bottom = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.navigationBars()).bottom else @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            v.setPadding(pad, px(10), pad, pad + bottom)
            insets
        }

        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { if (sheet === dialog) sheet = null }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setWindowAnimations(android.R.style.Animation_InputMethod)   // 아래에서 올라오기
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.35f)
        }
        sheet = dialog
        dialog.show()
    }

    private fun startShake() {
        if (!shake || shakeOn || shakeHost == null || !this::appContext.isInitialized || !shakeToReport) return   // 쓰는 사람이 껐으면 센서도 안 켠다
        val sensors = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val acc = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        shakeOn = sensors.registerListener(shakeListener, acc, SensorManager.SENSOR_DELAY_GAME)   // 초당 약 50번 — 0.25초 창에 표본이 넉넉하게(Seismic 원본은 FASTEST)
    }

    private fun stopShake() {
        if (!shakeOn) return
        (appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.unregisterListener(shakeListener)
        shakeOn = false
    }

    /** 화면 전체 웹뷰 창. 색·글·배치는 웹 화면이 정한다 — 여기는 다리·뒤로 가기·인셋(시스템 막대·키보드)뿐. */
    @SuppressLint("SetJavaScriptEnabled")
    private class Screen(val owner: Activity, val url: String, val shot: String?) {
        private val dark = (owner.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        private val web = WebView(owner)
        private val dialog = object : Dialog(owner, android.R.style.Theme_DeviceDefault_NoActionBar) {
            @Deprecated("기기 뒤로 가기: 화면에 back — 대화 안이면 목록으로, 맨 앞이면 화면이 close를 보낸다")
            override fun onBackPressed() { if (loaded) send(JSONObject().put("type", "back")) else dismiss() }
        }
        private var loaded = false

        fun show() {
            val bg = if (dark) Color.rgb(0x0f, 0x11, 0x15) else Color.rgb(0xf6, 0xf7, 0xf9)
            val root = FrameLayout(owner).apply { setBackgroundColor(bg) }
            web.setBackgroundColor(bg)
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            for (name in listOf(BRIDGE, IssuecatOld.BRIDGE)) web.addJavascriptInterface(Bridge(), name)
            web.webViewClient = Client()
            web.webChromeClient = Chrome()
            root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // 시스템 막대·화면 구멍·키보드만큼 안쪽으로 — 입력창이 키보드 위에 보인다
            root.setOnApplyWindowInsetsListener { v, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                    v.setPadding(i.left, i.top, i.right, i.bottom)
                } else {
                    @Suppress("DEPRECATION") v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                }
                insets
            }
            dialog.setContentView(root)
            dialog.setOnDismissListener {
                for (name in listOf(BRIDGE, IssuecatOld.BRIDGE)) web.removeJavascriptInterface(name)
                web.destroy()
                if (screen === this) { screen = null; flushOutbox(); refreshUnread() }
            }
            dialog.window?.apply {
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                @Suppress("DEPRECATION") setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                if (Build.VERSION.SDK_INT >= 30) setDecorFitsSystemWindows(false)
                @Suppress("DEPRECATION") run { statusBarColor = Color.TRANSPARENT; navigationBarColor = Color.TRANSPARENT }
                if (Build.VERSION.SDK_INT >= 30) {
                    val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    insetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
                }
            }
            dialog.show()
            web.loadUrl(url)
        }

        fun dismiss() { if (dialog.isShowing) dialog.dismiss() }

        fun send(m: JSONObject) {
            main.post { web.evaluateJavascript(receiveJS(m.toString()), null) }
        }

        private inner class Bridge {
            @JavascriptInterface
            fun postMessage(s: String) {
                val m = runCatching { JSONObject(s) }.getOrNull() ?: return
                if (!m.has(MARK) && !m.has(IssuecatOld.MARK)) return
                main.post { handle(m, this@Screen) }
            }
        }

        // 사진 붙이기: 화면의 파일 고르기 → 안드로이드 고르기 창. 결과는 창 주인 Activity에 붙인 보이지 않는 조각(android.app.Fragment)이 받는다 — androidx 없이.
        // 여러 장: livechat/chat-window-android FileSharing.kt:15-73(MIT, @a891496)의 꼴 — <input multiple>이면 여러 장 고르기(GetMultipleContents와 같은
        // ACTION_GET_CONTENT + EXTRA_ALLOW_MULTIPLE), 카메라 인텐트는 내지 않는다(FileProvider·권한이 필요 없게). 결과는 ClipData까지 읽는다.
        private inner class Chrome : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                val intent = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
                if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                return pickFile(owner, intent, cb)
            }
        }

        private inner class Client : WebViewClient() {
            private val ours = Uri.parse(baseURL).authority
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.authority == ours || r.url.scheme == "about" || r.url.scheme == "data") return false
                runCatching { owner.startActivity(Intent(Intent.ACTION_VIEW, r.url)) } // 우리 주소 밖 고리는 브라우저로
                return true
            }
            override fun onPageFinished(v: WebView, u: String) { loaded = true }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) { if (r.isForMainFrame) offline() }
            override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, e: WebResourceResponse) { if (r.isForMainFrame && e.statusCode >= 500) offline() }
        }

        // 망이 없거나 서버가 안 받으면: 흰 화면에 갇히지 않게 한 줄과 닫기·다시 시도
        private fun offline() {
            loaded = true
            val ko = Locale.getDefault().language == "ko"
            val msg = if (ko) "연결할 수 없어요. 인터넷 연결을 확인하고 다시 열어 주세요." else "Can't connect. Check your connection and try again."
            val html = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="light dark">
<body style="margin:0;height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:14px;padding:24px;box-sizing:border-box;font:15px sans-serif;text-align:center">
<p style="margin:0;line-height:1.6">$msg</p><div style="display:flex;gap:10px">
<button onclick="location.replace('${url.replace("'", "%27")}')" style="font:inherit;height:44px;padding:0 20px;border-radius:22px">${if (ko) "다시 시도" else "Retry"}</button>
<button onclick="$BRIDGE.postMessage(JSON.stringify({$MARK:1,type:'close'}))" style="font:inherit;height:44px;padding:0 20px;border-radius:22px">${if (ko) "닫기" else "Close"}</button></div></body>"""
            web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        }
    }

    // 고르기 창의 결과를 받는 보이지 않는 조각. 하나만 걸고, 끝나면 뗀다.
    @Suppress("DEPRECATION")
    private fun pickFile(owner: Activity, intent: Intent, cb: ValueCallback<Array<Uri>>): Boolean {
        val fm = owner.fragmentManager ?: return false.also { cb.onReceiveValue(null) }
        val f = PickFragment()
        f.callback = cb
        f.intent = intent
        return runCatching { fm.beginTransaction().add(f, "issuecat-pick").commitAllowingStateLoss(); true }.getOrElse { cb.onReceiveValue(null); false }
    }

    @Suppress("DEPRECATION")
    class PickFragment : android.app.Fragment() {
        internal var callback: ValueCallback<Array<Uri>>? = null
        internal var intent: Intent? = null
        override fun onCreate(b: Bundle?) {
            super.onCreate(b)
            val i = intent
            if (i == null || callback == null) { finish(); return }
            runCatching { startActivityForResult(Intent.createChooser(i, null), 4808) }.onFailure { callback?.onReceiveValue(null); callback = null; finish() }
        }
        @Deprecated("android.app.Fragment 결과 받기")
        override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
            if (requestCode == 4808) {
                callback?.onReceiveValue(pickedUris(resultCode, data))
                callback = null
                finish()
            }
        }
        private fun finish() { runCatching { fragmentManager?.beginTransaction()?.remove(this)?.commitAllowingStateLoss() } }

        /** 고른 것들: 여러 장은 ClipData, 한 장은 data. 취소·빈 결과는 null(WebView가 다시 고를 수 있게 — 안드로이드 문서의 취소 값). 10장까지(화면도 같은 수만 받는다). */
        private fun pickedUris(resultCode: Int, data: Intent?): Array<Uri>? {
            if (resultCode != Activity.RESULT_OK || data == null) return null
            val list = ArrayList<Uri>()
            data.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i)?.uri?.let { list.add(it) } }
            if (list.isEmpty()) data.data?.let { list.add(it) }
            return if (list.isEmpty()) null else list.take(10).toTypedArray()
        }
    }
}

// ---- 옛 코드 호환 — 앞 판(옛 이름 Cuelen·문제콕) 앱 코드·파일과 섞여도 돌게 하는 이름을 여기 모읍니다.

/** 옛 이름들. 저장 자리 이름은 앞 판이 쓰던 값 그대로입니다 — 바꾸면 저장한 대화 열쇠·푸시 토큰·못 보낸 문의·로그인 상태를 잃어요. */
private object IssuecatOld {
    /** 저장 자리(SharedPreferences): 대화 열쇠·푸시 토큰·못 보낸 문의 */
    const val PREFS = "cuelen"
    /** 이용 기록 파일(IssuecatUsage.kt·앞 판 Munjaekok.kt)과 나누는 자리 — 지금 로그인 상태("user")·시험 표시("test") */
    const val USER_PREFS = "cuelen.user"
    /** 앞 판 서버가 보낸 답 푸시의 표시 칸 이름 — 그 칸으로 온 푸시도 받는다 */
    const val PUSH_MARK = "munjaekok"
    /** 앞 판 문의 화면이 찾던 다리 이름·메시지 칸·받는 곳 — 다리는 둘 다 걸고, 메시지는 어느 칸이든 받는다 */
    const val BRIDGE = "CuelenBridge"
    const val MARK = "cuelen"
    const val SCREEN_OBJECT = "Cuelen"
}

/**
 * 옛 이름(Cuelen) — 앞 판 Cuelen.kt를 이 파일로 바꿔 넣으면 앱의 Cuelen.configure·Cuelen.open·Cuelen.SavedThread 같은 코드를 고치지 않아도 그대로 돕니다.
 * 하는 일은 모두 Issuecat에 넘깁니다(저장한 대화·로그인·푸시 토큰도 같은 곳). 두 파일을 같이 두지는 않아요(같은 패키지에 Cuelen이 둘이 돼요).
 */
object Cuelen {
    const val VERSION = Issuecat.VERSION
    @JvmOverloads
    fun configure(context: Context, installKey: String, baseURL: String = "https://issuecat.com", app: String? = null, capture: Boolean = true, test: Boolean = false, accent: String? = null, accentDark: String? = null, locale: String? = null) =
        Issuecat.configure(context, installKey, baseURL, app, capture, test, accent, accentDark, locale)
    @JvmOverloads
    fun identify(id: String, name: String? = null, email: String? = null, hash: String? = null, avatar: String? = null, company: String? = null) = Issuecat.identify(id, name, email, hash, avatar, company)
    @JvmStatic
    fun setContext(context: Map<String, String>) = Issuecat.setContext(context)
    @JvmOverloads
    fun open(activity: Activity, thread: String? = null, kind: String? = null, view: String? = null) = Issuecat.open(activity, thread, kind, view)
    @JvmStatic
    fun onUnread(callback: (Int) -> Unit) = Issuecat.onUnread(callback)
    @JvmOverloads
    fun registerPush(token: String, platform: String = "fcm") = Issuecat.registerPush(token, platform)
    @JvmStatic
    fun onPushReady(callback: (Boolean) -> Unit) = Issuecat.onPushReady(callback)
    @JvmStatic
    fun reset() = Issuecat.reset()
    data class SavedThread(val reportId: String, val threadKey: String)
    @JvmStatic
    fun importThreads(threads: List<SavedThread>) = Issuecat.importThreads(threads.map { Issuecat.SavedThread(it.reportId, it.threadKey) })
    @JvmStatic
    fun threadId(fromPush: Map<String, String>): String? = Issuecat.threadId(fromPush)
}
