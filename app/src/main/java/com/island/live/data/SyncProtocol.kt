package com.island.live.data

import com.island.live.domain.ServerMessage
import org.json.JSONException
import org.json.JSONObject

/**
 * 双端同步协议编解码（Android 侧）。
 *
 * 协议文本（与 server/server.js、web/index.html 保持完全一致）：
 * ```
 * 客户端 → 服务端
 *   {"type":"hello","status":"expanded"|"collapsed"}   // 建连握手，携带本端状态
 *   {"action":"toggle","status":"expanded"|"collapsed"} // 本地切换后广播
 *   {"type":"ping"}                                     // 应用层心跳（20s）
 *
 * 服务端 → 客户端
 *   {"type":"hello","id":"a1b2","clients":2}            // 握手应答
 *   {"action":"toggle","status":"...","from":"a1b2","ts":...} // 广播（不回声给发送方）
 *   {"action":"sync","status":"...","clients":2}        // 状态快照
 *   {"type":"pong","ts":...}                            // 心跳应答
 * ```
 */
object SyncProtocol {
    const val STATUS_EXPANDED = "expanded"
    const val STATUS_COLLAPSED = "collapsed"

    fun statusOf(expanded: Boolean): String = if (expanded) STATUS_EXPANDED else STATUS_COLLAPSED

    fun parseStatus(status: String?): Boolean? = when (status) {
        STATUS_EXPANDED -> true
        STATUS_COLLAPSED -> false
        else -> null
    }

    fun toggleMessage(expanded: Boolean): String =
        JSONObject().put("action", "toggle").put("status", statusOf(expanded)).toString()

    fun helloMessage(expanded: Boolean): String =
        JSONObject().put("type", "hello").put("status", statusOf(expanded)).toString()

    fun pingMessage(): String = JSONObject().put("type", "ping").toString()

    /** 容错解析：非 JSON / 未知字段 / 非法 status 一律返回 null，不抛异常。 */
    fun parseServerMessage(text: String): ServerMessage? = try {
        val json = JSONObject(text)
        val status = parseStatus(json.optString("status"))
        when {
            json.optString("type") == "pong" -> ServerMessage.Pong(json.optLong("ts", 0L))
            json.optString("type") == "hello" -> ServerMessage.Hello(
                id = json.optString("id"),
                clients = json.optInt("clients", 0),
                expanded = status,
            )
            json.optString("action") == "toggle" && status != null -> ServerMessage.Toggle(
                expanded = status,
                from = if (json.isNull("from")) null else json.optString("from").ifEmpty { null },
            )
            json.optString("action") == "sync" && status != null -> ServerMessage.Sync(
                expanded = status,
                clients = json.optInt("clients", 0),
            )
            else -> null
        }
    } catch (_: JSONException) {
        null
    }
}
