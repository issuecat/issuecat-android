// 받는 곳: https://issuecat.com/sdk/IssuecatInbox.kt 옛 이름 MunjaekokInbox(패키지 net.hiniki.cuelen): 이미 붙은 앱은 옛 주소 /sdk/MunjaekokInbox.kt로 다시 받으면 코드를 고치지 않아도 그대로 돕니다. 두 파일을 같이 두지는 않습니다.
package com.issuecat

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/**
 * IssueChat 답 받기 — 앱이 보낸 신고의 운영자 답을 읽고, 답장하고, 새 답 수를 묻습니다. 화면 스레드가 아닌 곳에서 부릅니다.
 * 신고를 보낼 때 받은(또는 만든) reportId·threadKey를 앱 저장소에 두고 여기에 넘깁니다. threadKey는 그 대화 하나만 여는 비밀입니다.
 */
object IssuecatInbox {
    var origin = ""
    var installKey = ""
    var userAgent = ""

    /** author: "operator"(운영자) · "user"(고객). createdAt: ISO 시각 */
    data class Message(val id: String, val author: String, val body: String, val createdAt: String)

    /** status: "new" 접수됨 · "open" 확인 중 · "resolved" 해결됨. unread: 이번에 열기 전까지 안 읽은 운영자 답 수(열면 읽은 것이 됩니다) */
    data class Thread(val reportId: String, val summary: String, val status: String, val messages: List<Message>, val unread: Int)

    /** 서버가 2xx가 아닌 코드를 줬습니다(404: 열쇠·번호가 틀렸거나 신고가 지워졌습니다 · 429: 잠시 뒤 다시). */
    class Failure(val status: Int) : IOException("issuecat $status")

    /** 대화 한 개를 읽습니다. 읽으면 그 대화의 새 답 수가 0이 됩니다. */
    fun thread(reportId: String, threadKey: String): Thread {
        val o = JSONObject(call("GET", "/v1/ingest/threads/${URLEncoder.encode(reportId, "UTF-8")}", null, threadKey))
        val list = o.getJSONArray("messages")
        val messages = (0 until list.length()).map { i ->
            val m = list.getJSONObject(i)
            Message(m.getString("id"), m.getString("author"), m.getString("body"), m.getString("createdAt"))
        }
        return Thread(o.getString("reportId"), o.getString("summary"), o.getString("status"), messages, o.getInt("unread"))
    }

    /** 고객 답장을 보냅니다. messageId는 글마다 한 번 만들어 다시 보낼 때 같은 값을 줍니다(두 번 안 쌓입니다). */
    fun reply(reportId: String, threadKey: String, text: String, messageId: String = UUID.randomUUID().toString()) {
        val body = JSONObject().put("installKey", installKey).put("threadKey", threadKey).put("body", text).put("messageId", messageId)
        call("POST", "/v1/ingest/threads/${URLEncoder.encode(reportId, "UTF-8")}/messages", body, null)
    }

    /** 여러 신고의 새 답 수(reportId → 수)를 한 번에 묻습니다(읽음으로 바꾸지 않습니다). 앱이 켜질 때·앞으로 올 때 불러 배지를 그립니다. */
    fun unread(threads: List<Pair<String, String>>): Map<String, Int> {
        val list = JSONArray()
        threads.forEach { (reportId, threadKey) -> list.put(JSONObject().put("reportId", reportId).put("threadKey", threadKey)) }
        val o = JSONObject(call("POST", "/v1/ingest/threads/unread", JSONObject().put("installKey", installKey).put("threads", list), null)).getJSONObject("unread")
        return o.keys().asSequence().associateWith { o.getInt(it) }
    }

    private fun call(method: String, path: String, body: JSONObject?, threadKey: String?): String {
        val conn = URL("${origin.trimEnd('/')}$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("x-issuecat-key", installKey)
            if (threadKey != null) conn.setRequestProperty("x-issuecat-thread", threadKey)
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = conn.responseCode
            if (status !in 200..299) throw Failure(status)
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
