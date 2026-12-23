// 받는 곳: https://issuecat.com/sdk/IssuecatUsage.kt · 안내: https://issuecat.com/install/mobile/android.md
// 옛 이름 Munjaekok(패키지 net.hiniki.cuelen): 이미 붙은 앱은 옛 주소 /sdk/Munjaekok.kt로 다시 받으면 코드를 고치지 않아도 그대로 돕니다.
// 이 파일로 바꾸면 import만 새 패키지로 고치고 Munjaekok.… 코드는 그대로 둬도 됩니다(맨 아래 「옛 코드 호환」). 옛 파일(Munjaekok.kt)은 지웁니다.
// 상담창(Issuecat.kt)도 넣었다면 Issuecat.identify·Issuecat.reset 한 번으로 여기도 같이 바뀝니다(이 파일의 identify·reset을 따로 안 불러도 됩니다).
package com.issuecat

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Issuecat 이용 기록 보내기 — 안드로이드 기본 도구만 씁니다(라이브러리 없음). 파일 하나를 앱에 넣습니다. 어느 스레드에서 불러도 됩니다(flush만 화면 스레드 밖에서). */
object IssuecatUsage {
    private var endpoint = ""
    private var app = ""
    private var userAgent = ""
    private var deviceId = ""
    private var userId: String? = null
    private var stopped = false
    private var sessionId = UUID.randomUUID().toString()   // 앱을 켤 때마다 새 방문
    private val pending = mutableListOf<JSONObject>()
    private var prefs: android.content.SharedPreferences? = null   // 못 보낸 줄은 기기에 남아 앱을 다시 켜도 보냅니다
    private var linkedUser: SharedPreferences? = null
    /** 상담창 SDK(Issuecat.kt)의 로그인·로그아웃을 듣는다 — SharedPreferences는 듣는 것을 약하게 쥐어서 여기 쥐어 둡니다 */
    private val linkedListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key -> if (key == null || key == "user") followLinked(sp, onlyLogin = false) }

    /**
     * 이번 실행에서 configure를 부른 때 — 사람이 앱 화면을 처음 연 뒤에는 null. 휴대폰은 푸시(FCM)·예약 작업(WorkManager)으로 사람 없이도 앱을 켜고, 이때도 Application.onCreate가 돕니다.
     * 화면(Activity)이 처음 보인 때부터 방문입니다 — 그 전에 남긴 줄에는 배경 표시(\$background)를 답니다.
     * 순정: PostHog Android(MIT)의 앱 열림 판정(화면이 처음 시작될 때) + Sentry Android(MIT)의 isForegroundImportance(지금 앞에 있는 앱인가).
     */
    private var launchedAt: Long? = System.currentTimeMillis()
    private var recorded = false                          // 이번 실행에서 줄을 하나라도 남겼나 — 남긴 것이 없으면 새로 열 방문도 없습니다
    private val opening = mutableMapOf<String, Pair<String, Map<String, Any?>?>>()   // 앱이 마지막으로 남긴 시작 줄·화면 — 방문을 새로 열 때 다시 남깁니다(시작 줄은 앱이 안 남겼어도 늘)
    /** 켜지고 이 안에 화면이 보이면 보통 켜기(쌓인 줄이 이 방문의 첫 줄), 넘으면 뒤에서 켜져 있던 앱(화면이 보인 때부터 새 방문). 그때까지는 보내기도 미룹니다 */
    private const val LAUNCH_GRACE_MS = 2000L
    private var watching = false

    private fun watchFirstScreen(context: Context) {
        val application = context.applicationContext as? Application
        if (watching || launchedAt == null) return
        watching = true
        launchedAt = System.currentTimeMillis()
        if (application == null || context is Activity) return opened()
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private fun seen() { application.unregisterActivityLifecycleCallbacks(this); opened() }
            override fun onActivityStarted(activity: Activity) = seen()
            override fun onActivityResumed(activity: Activity) = seen()
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        // 앱을 쓰는 중에 늦게 부른 configure(화면의 onResume·동의를 받은 뒤·다른 스레드)는 화면 시작 알림이 이미 지나갔습니다 — 지금 앞에 있는 앱이면 이미 연 것입니다
        val now = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
        if (now.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) opened()
    }

    /** 사람이 앱 화면을 처음 열었습니다. 보통 켜기면 켜진 뒤 쌓인 줄이 이 방문의 첫 줄이고(배경 표시를 뗌), 뒤에서 켜져 있던 앱이면 지금부터 새 방문입니다. */
    @Synchronized
    private fun opened() {
        val launched = launchedAt ?: return
        launchedAt = null
        if (recorded && System.currentTimeMillis() - launched > LAUNCH_GRACE_MS) {
            sessionId = UUID.randomUUID().toString()
            val start = opening["\$session_start"]
            track("\$session_start", start?.first ?: "", start?.second)
            opening["\$pageview"]?.let { (path, props) -> track("\$pageview", path, props) }
            return
        }
        for (e in pending) if (e.optString("s") == sessionId) e.optJSONObject("x")?.let { x -> x.remove("\$background"); if (x.length() == 0) e.remove("x") }
        savePending()
    }

    private var test = false
    /**
     * 이 앱이 시험판으로 도나 — 묶음의 pre로 보내면 Issuecat이 이 기기를 손님 숫자에서 뺍니다(「우리 팀 포함」으로 다시 봅니다). 정식판은 null.
     * "robot": 플레이 사전 출시 보고서·Firebase Test Lab 기기(시스템 설정 firebase.test.lab) · "dev": 디버그 빌드(android:debuggable).
     * 문의·신고는 이 값과 상관없이 신고함에 그대로 갑니다.
     */
    var buildKind: String? = null
        private set

    /**
     * 앱이 켜질 때 한 번(Application.onCreate). userAgent는 앱 이름이 든 값(okhttp·curl 같은 기본 이름표는 로봇으로 셉니다).
     * test = true면 이 기기의 행동·녹화가 설치 확인 시험 기록으로 갑니다 — 고객 숫자에 안 섞이고 check의 test로 셉니다. 개발 판에서만 켭니다(예: BuildConfig.DEBUG).
     * 상담창 SDK를 Issuecat.configure(…, test = true)로 열었으면 여기는 안 켜도 같이 시험입니다.
     */
    @Synchronized
    fun configure(context: Context, origin: String, installKey: String, app: String, userAgent: String, test: Boolean = false) {
        endpoint = "${origin.trimEnd('/')}/v1/ingest/t/$installKey/e"
        this.app = app
        this.userAgent = userAgent
        this.test = test
        val prefs = context.getSharedPreferences(IssuecatUsageOld.PREFS, Context.MODE_PRIVATE)
        this.prefs = prefs
        deviceId = prefs.getString("device", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("device", it).apply()   // 기기 번호: 처음 한 번 만들어 저장
        }
        buildKind = when {
            runCatching { Settings.System.getString(context.contentResolver, "firebase.test.lab") == "true" }.getOrDefault(false) -> "robot"
            context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 -> "dev"
            else -> null
        }
        val saved = JSONArray(prefs.getString("pending", "[]"))
        for (k in 0 until saved.length()) pending.add(saved.getJSONObject(k))
        watchFirstScreen(context)
        startReplay(context, origin, installKey, app, userAgent)
        if (linkedUser == null) {
            val sp = context.getSharedPreferences(IssuecatUsageOld.USER_PREFS, Context.MODE_PRIVATE)
            linkedUser = sp
            sp.registerOnSharedPreferenceChangeListener(linkedListener)
            followLinked(sp, onlyLogin = true)   // 상담창 SDK가 이 실행에서 먼저 로그인을 알렸으면 지금 그 사람을 집습니다
        }
    }

    /** 화면 녹화 파일(IssuecatReplay.kt)이 같은 앱에 있으면 같은 방문 번호로 녹화를 켭니다 — 녹화를 할지·얼마나·무엇을 가릴지는 녹화 파일이
     *  운영 화면 설정(기록 수집 › 녹화 양·화면 가림)을 받아 따릅니다. 녹화 파일이 없으면 아무 일도 없습니다(두 파일이 서로를 몰라도 컴파일됩니다). */
    private var replay: Class<*>? = null
    private fun startReplay(context: Context, origin: String, installKey: String, app: String, userAgent: String) {
        val cls = runCatching { Class.forName("com.issuecat.IssuecatReplay") }.getOrNull() ?: return
        replay = cls
        val visit: () -> Pair<String, String> = { ids }
        runCatching {
            cls.getMethod("issuecatAutoStart", Context::class.java, String::class.java, String::class.java, String::class.java, String::class.java, Function0::class.java)
                .invoke(null, context, origin, installKey, app, userAgent, visit)
        }
    }
    private fun tellReplay(method: String, vararg args: String) {
        val cls = replay ?: return
        runCatching { if (args.isEmpty()) cls.getMethod(method).invoke(null) else cls.getMethod(method, String::class.java).invoke(null, args[0]) }
    }

    /** 문제가 났다고 녹화에 알립니다(녹화 양 「오류가 난 방문만」에서 이 방문을 앞 30초부터 보냅니다). \$error·실패한 \$api(5xx·인터넷 없음)·실패한 작업은 저절로 알립니다. */
    fun trouble() = tellReplay("trouble")

    private fun isTrouble(name: String, props: Map<String, Any?>?): Boolean = when (name) {
        "\$error" -> true
        "\$op" -> props?.get("phase") == "fail"
        "\$api" -> props?.get("error") != null ||
            ((props?.get("status") as? Number)?.toInt()?.let { it == 0 || it >= 500 } ?: (props?.get("ok") == false))
        else -> false
    }

    /** 상담창 SDK가 이 실행에서 시험 표시를 켰나(나누는 자리의 "test" — 지난 실행 값은 pid로 거릅니다) */
    private fun linkedTestOn(): Boolean {
        val t = linkedUser?.getString("test", null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false
        return t.optInt("pid") == Process.myPid() && t.optBoolean("on")
    }

    /** 상담창 SDK가 적은 로그인 상태를 따라갑니다. 지난 실행에 적힌 것(pid가 다름)은 안 집습니다. */
    private fun followLinked(sp: SharedPreferences, onlyLogin: Boolean) {
        val u = sp.getString("user", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (u != null && u.optInt("pid") == Process.myPid() && u.optString("id").isNotEmpty()) {
            identify(u.getString("id"), email = u.optString("email").ifEmpty { null }, name = u.optString("name").ifEmpty { null })
        } else if (u == null && !onlyLogin) reset()
    }

    /** 행동 하나를 쌓습니다. path는 화면 이름(예: "/home"). */
    @Synchronized
    fun track(name: String, path: String = "", props: Map<String, Any?>? = null) {
        if (stopped) return
        recorded = true
        val event = JSONObject()
            .put("n", name)
            .put("t", System.currentTimeMillis())
            .put("p", path)
            .put("i", UUID.randomUUID().toString())        // 행동 번호: 같은 번호를 다시 보내도 한 번만 저장됩니다
            .put("s", sessionId)                           // 줄마다 그때의 방문·기기와
            .put("u", userId ?: JSONObject.NULL)           // 사람 — 로그아웃·다음 실행 뒤에 보내도 그대로입니다
        if (deviceId.isNotEmpty()) event.put("a", deviceId)
        if (name == "\$session_start" || name == "\$pageview") opening[name] = path to props
        val x = if (launchedAt == null) props else props.orEmpty() + ("\$background" to true)
        if (x != null) event.put("x", JSONObject(x))
        pending.add(event)
        savePending()
        if (isTrouble(name, props)) tellReplay("trouble")
    }

    /** 쌓인 줄을 기기에 적습니다(synchronized 안에서만 부릅니다) */
    private fun savePending() { prefs?.edit()?.putString("pending", JSONArray(pending).toString())?.apply() }

    /** 화면이 바뀔 때. 상담창(Issuecat.kt)도 넣었다면 이 이름이 신고의 「앱 화면」으로도 붙습니다(나누는 자리의 "screen" — Issuecat.setScreen과 같은 값). */
    fun screen(path: String, title: String? = null) {
        track("\$pageview", path, title?.let { mapOf("title" to it) })
        tellReplay("screen", path)
        linkedUser?.edit()?.putString("screen", JSONObject().put("name", path.take(200)).put("pid", Process.myPid()).toString())?.apply()
    }

    /**
     * 오래 걸리는 작업(영상 만들기·파일 내보내기 등)의 시작·단계·실패·끝남을 남깁니다(\$op). 같은 단계 실패와, 정한 시간(기본 30분, timeoutMs) 동안
     * 신호가 없는 「끝나지 않은 작업」이 숨은 문제에 들어갑니다(서버 요청이 모두 200이어도). 단계를 알리는 동안은 오래 걸려도 정상입니다.
     * 같은 이름의 작업을 나란히 돌리면 key로 가릅니다(같은 기기·이름·key는 방문을 넘어 한 작업으로 이어 봅니다).
     */
    fun startOperation(name: String, key: String? = null, timeoutMs: Long? = null, path: String = "") =
        operation("start", name, key = key, timeoutMs = timeoutMs, path = path)
    fun operationStep(name: String, step: String, key: String? = null, path: String = "") =
        operation("step", name, key = key, step = step, path = path)
    /** step을 안 주면 마지막으로 알린 단계에서 실패한 것으로 셉니다. reason은 "error"·"abandoned"·"other" */
    fun failOperation(name: String, step: String? = null, message: String? = null, reason: String? = null, key: String? = null, path: String = "") =
        operation("fail", name, key = key, step = step, message = message, reason = reason, path = path)
    fun succeedOperation(name: String, key: String? = null, path: String = "") =
        operation("ok", name, key = key, path = path)
    private fun operation(phase: String, name: String, key: String? = null, step: String? = null, message: String? = null, reason: String? = null, timeoutMs: Long? = null, path: String) {
        val p = mutableMapOf<String, Any?>("op" to name.take(80), "phase" to phase)
        if (!key.isNullOrEmpty()) p["key"] = key.take(128)
        if (!step.isNullOrEmpty()) p["step"] = step.take(80)
        if (!message.isNullOrEmpty()) p["message"] = message.take(300)
        if (!reason.isNullOrEmpty()) p["reason"] = reason
        if (timeoutMs != null && timeoutMs > 0) p["timeout_ms"] = timeoutMs
        track("\$op", path, p)
    }

    /** 로그인한 사람을 알립니다. 이 뒤에 쌓는 줄의 u에 실립니다. 같은 사람을 다시 알리면 건너뜁니다(상담창 SDK와 둘 다 불러도 \$identify는 한 번). */
    @Synchronized
    fun identify(id: String, email: String? = null, name: String? = null) {
        if (userId == id) return
        userId = id
        track("\$identify", props = mapOf("user_id" to id, "email" to email, "name" to name).filterValues { it != null })
    }

    /** 로그아웃: 웹과 같이 새 고객(새 기기 번호·새 방문)으로 시작합니다. 앞 사람의 쌓인 줄은 그 사람·방문 그대로 나갑니다. 이미 로그아웃한 뒤면 건너뜁니다 */
    @Synchronized
    fun reset() {
        if (userId == null) return
        track("\$logout")                                  // 로그아웃 줄은 나가는 사람·방문으로 남습니다
        userId = null
        sessionId = UUID.randomUUID().toString()
        deviceId = UUID.randomUUID().toString()
        prefs?.edit()?.putString("device", deviceId)?.apply()
    }

    /** 이 기기·이 방문의 번호입니다. 신고 보내기(IssuecatReport.kt)가 신고에 실어서, 운영자가 신고에서 이 방문의 신고 전 행동으로 바로 갑니다. */
    val ids: Pair<String, String> @Synchronized get() = deviceId to sessionId

    /**
     * 쌓인 행동을 보냅니다. 화면 스레드가 아닌 곳에서 부릅니다(예: Thread { IssuecatUsage.flush() }.start()).
     * 응답 코드를 돌려줍니다(0은 인터넷 없음, null은 보낼 것 없음).
     */
    fun flush(): Int? {
        val wait = synchronized(this) { if (endpoint.isEmpty() || pending.isEmpty()) null else launchedAt?.let { it + LAUNCH_GRACE_MS - System.currentTimeMillis() } } ?: 0
        if (wait > 0) Thread.sleep(minOf(wait, LAUNCH_GRACE_MS))
        val (batch, body) = synchronized(this) {
            if (stopped || endpoint.isEmpty() || pending.isEmpty()) return null
            val take = pending.take(500)
            repeat(take.size) { pending.removeAt(0) }
            savePending()
            val json = JSONObject()
                .put("v", 1).put("app", app).put("a", deviceId).put("s", sessionId).put("w", sessionId)
                .put("u", userId ?: JSONObject.NULL)
                .put("sent", System.currentTimeMillis())
                .put("e", JSONArray(take))
                .apply { if (test || linkedTestOn()) put("test", true) }
                .apply { buildKind?.let { put("pre", it) } }
                .toString()
            take to json
        }
        val status = try {
            val conn = URL(endpoint).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("User-Agent", userAgent)
                conn.outputStream.use { it.write(body.toByteArray()) }
                conn.responseCode
            } finally {
                conn.disconnect()
            }
        } catch (e: IOException) {
            0
        }
        synchronized(this) {
            when (status) {
                401, 403 -> { stopped = true; pending.clear(); savePending() }   // 모르는 설치키·꺼진 서비스: 더 보내도 같습니다
                in 200..299, 400, 413 -> Unit                      // 성공, 또는 이 묶음은 받을 수 없어서 버립니다
                else -> { pending.addAll(0, batch); savePending() }  // 인터넷 없음·408·429·5xx: 나중에 같은 행동 번호로 다시
            }
        }
        return status
    }
}

// ---- 옛 코드 호환 — 앞 판(옛 이름 Cuelen·문제콕) 앱 코드·파일과 섞여도 돌게 하는 이름을 여기 모읍니다.

/** 옛 이름(Munjaekok) — 앞 판 코드의 Munjaekok.configure·Munjaekok.track 같은 줄이 import만 바꾸면 그대로 돌아갑니다 */
typealias Munjaekok = IssuecatUsage

/** 저장 자리 이름 — 앞 판이 쓰던 값 그대로입니다. 바꾸면 기기 번호·못 보낸 줄·상담창과 나누는 로그인 상태를 잃습니다. */
private object IssuecatUsageOld {
    /** 이 파일의 자리: 기기 번호("device")·못 보낸 줄("pending") */
    const val PREFS = "munjaekok"
    /** 상담창 SDK(Issuecat.kt·앞 판 Cuelen.kt)와 나누는 자리 — 지금 로그인 상태("user")·시험 표시("test")·지금 화면 이름("screen") */
    const val USER_PREFS = "cuelen.user"
}
