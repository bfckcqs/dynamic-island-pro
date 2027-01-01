package com.island.live.core

/**
 * WebSocket 地址规范化：
 * - 接受 `192.168.1.100:8080` / `192.168.1.100` / `ws://192.168.1.100:8080` / `wss://host/path`
 * - 缺省协议补 `ws://`，缺省端口补 `8080`，去掉末尾多余的 `/`
 */
object WsUrl {
    private val SCHEME = Regex("^wss?://", RegexOption.IGNORE_CASE)

    fun normalize(raw: String): String {
        var value = raw.trim().replace(" ", "")
        if (value.isEmpty()) return Prefs.DEFAULT_WS_URL
        if (!SCHEME.containsMatchIn(value)) value = "ws://$value"
        value = value.trimEnd('/')
        val authority = value.substringAfter("://")
        if (!authority.contains('/') && !authority.contains(':')) {
            value = "$value:8080"
        }
        return value
    }

    fun hostOf(url: String): String =
        url.substringAfter("://", url).substringBefore('/').substringBefore(':').lowercase()

    /** 真机 / 局域网联调时常见的误填回环地址 */
    fun isLoopback(url: String): Boolean =
        hostOf(url) in setOf("localhost", "127.0.0.1", "0.0.0.0", "::1", "[::1]")
}
