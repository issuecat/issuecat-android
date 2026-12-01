// 받는 곳: https://issuecat.com/sdk/IssuecatPush.kt 옛 이름 MunjaekokPush(패키지 net.hiniki.cuelen): 이미 붙은 앱은 옛 주소 /sdk/MunjaekokPush.kt로 다시 받으면 코드를 고치지 않아도 그대로 돕니다. 두 파일을 같이 두지는 않습니다.
package com.issuecat

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * IssueChat 답 푸시 — 운영자가 답하면 IssueChat이 내 앱으로 「답이 왔어요」 푸시(FCM)를 보냅니다. 앱은 기기 토큰을 대화에 등록하기만 합니다.
 * 서비스 설정 「앱 고객에게 푸시」에 Firebase 서비스 계정 JSON을 먼저 올립니다. 주소·설치키는 IssuecatInbox의 값을 같이 씁니다. 화면 스레드가 아닌 곳에서 부릅니다.
 */
object IssuecatPush {
    /**
     * 이 기기를 대화들(reportId to threadKey)에 등록합니다. 신고를 보낸 뒤, 그리고 FirebaseMessagingService.onNewToken에서 저장한 대화 모두로 부릅니다.
     * 돌려주는 값이 false면 이 서비스에 FCM 열쇠가 아직 없습니다(등록은 됐습니다).
     */
    fun register(token: String, threads: List<Pair<String, String>>, provider: String = "fcm"): Boolean {
        var ready = false
        threads.forEach { (reportId, threadKey) ->
            val body = JSONObject().put("installKey", IssuecatInbox.installKey).put("threadKey", threadKey).put("provider", provider).put("token", token)
            ready = JSONObject(post("/v1/ingest/threads/${URLEncoder.encode(reportId, "UTF-8")}/push", body)).getBoolean("ready")
        }
        return ready
    }

    /** 이 기기를 이 서비스의 모든 대화에서 뺍니다(로그아웃·알림 끄기). */
    fun unregister(token: String) {
        post("/v1/ingest/threads/push/remove", JSONObject().put("installKey", IssuecatInbox.installKey).put("token", token))
    }

    /** 받은 푸시(RemoteMessage.data, 또는 알림을 눌러 연 Intent의 extras)가 IssueChat 답 푸시인가 */
    fun isIssuecatPush(data: Map<String, String?>): Boolean = (data["issuecat"] ?: data[OLD_PUSH_MARK]) == "reply"

    /** 누르면 열 대화 화면 주소(Custom Tabs·웹뷰로 엽니다). threadId는 신고 번호입니다 — 직접 그리는 앱은 그 번호로 IssuecatInbox.thread를 부릅니다. */
    fun threadUrl(data: Map<String, String?>): String? = if (isIssuecatPush(data)) data["threadUrl"] else null
    fun threadId(data: Map<String, String?>): String? = if (isIssuecatPush(data)) data["threadId"] else null

    private fun post(path: String, body: JSONObject): String {
        val conn = URL("${IssuecatInbox.origin.trimEnd('/')}$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", IssuecatInbox.userAgent)
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val status = conn.responseCode
            // 404: 열쇠·번호가 틀렸거나 신고가 지워졌습니다 — 그 대화는 목록에서 뺍니다 · 400: 토큰 꼴이 틀립니다
            if (status !in 200..299) throw IssuecatInbox.Failure(status)
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}

// ---- 옛 코드 호환 — 앞 판(옛 이름 Munjaekok) 앱 코드와 섞여도 돌게 하는 이름을 여기 모읍니다.

/** 앞 판 서버가 보낸 답 푸시의 표시 칸 이름 — 그 칸으로 온 푸시도 받습니다 */
private const val OLD_PUSH_MARK = "munjaekok"
