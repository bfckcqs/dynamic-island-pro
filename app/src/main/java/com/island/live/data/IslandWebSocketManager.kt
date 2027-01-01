package com.island.live.data

import android.os.SystemClock
import android.util.Log
import com.island.live.domain.ServerMessage
import com.island.live.domain.SyncManager
import com.island.live.domain.SyncStatus
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * OkHttp WebSocket 同步管理器。
 *
 * 生命周期：由悬浮窗 Service 的 onCreate 调用 [connect]、onDestroy 调用 [disconnect]，
 * 进程内单例（ServiceLocator），设置页只读状态不持有连接，因此不存在 Service 销毁后仍泄漏 socket 的问题。
 *
 * 可靠性设计：
 * 1. **指数退避重连**：500ms → 1000ms → 2000ms → 4000ms → 5000ms 封顶（上限 5 秒），连接成功立即归零；
 * 2. **应用层心跳**：每 20s 发送 `{"type":"ping"}`，服务端 65s 未收到任何消息即判定半开连接并踢掉；
 * 3. **代际号（generation）防串扰**：每次 connect / disconnect 令 generation 自增，
 *    旧 socket 的 onFailure / onClosed / 重连任务发现代际不匹配直接忽略，杜绝「断线后旧任务把新连接关掉」的竞态；
 * 4. **线程安全**：OkHttp 回调在子线程，对外状态经 StateFlow / SharedFlow 传递，UI 侧 collect 自动切主线程。
 */
class IslandWebSocketManager : SyncManager {

    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    private val _incoming = MutableSharedFlow<ServerMessage>(extraBufferCapacity = 32)

    override val status: StateFlow<SyncStatus> = _status.asStateFlow()
    override val incoming: SharedFlow<ServerMessage> = _incoming.asSharedFlow()

    @Volatile
    override var stateProvider: () -> Boolean = { false }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        // 读超时置 0：长连接不能因为「服务端暂时没消息」而被读超时掐断，存活由心跳 + 重连保证
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** 单线程调度器：串行执行心跳与重连任务，避免并发 openSocket */
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "island-ws").apply { isDaemon = true }
    }

    private val generation = AtomicInteger(0)
    private val lock = Any()

    @Volatile
    private var targetUrl: String? = null

    @Volatile
    private var shouldRun: Boolean = false

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var reconnectAttempt: Int = 0

    private var heartbeatTask: ScheduledFuture<*>? = null
    private var reconnectTask: ScheduledFuture<*>? = null

    override fun connect(url: String) {
        synchronized(lock) {
            if (shouldRun && targetUrl == url && webSocket != null) return
            teardownLocked(closeSocket = true)
            targetUrl = url
            shouldRun = true
            reconnectAttempt = 0
            openSocketLocked()
        }
    }

    override fun disconnect() {
        synchronized(lock) {
            shouldRun = false
            teardownLocked(closeSocket = true)
            targetUrl = null
            _status.value = SyncStatus.Idle
        }
    }

    override fun sendState(expanded: Boolean): Boolean {
        val socket = webSocket ?: return false
        if (_status.value !is SyncStatus.Connected) return false
        return socket.send(SyncProtocol.toggleMessage(expanded))
    }

    // ------------------------------------------------------------------ 内部实现

    /** 必须在持有 lock 时调用 */
    private fun openSocketLocked() {
        val url = targetUrl
        if (!shouldRun || url.isNullOrBlank()) return
        val gen = generation.incrementAndGet()
        val attempt = reconnectAttempt
        _status.value = if (attempt == 0) SyncStatus.Connecting else SyncStatus.Reconnecting(attempt, backoffDelayMs(attempt))
        val request = Request.Builder().url(url).build()
        val socket = client.newWebSocket(request, Listener(gen))
        webSocket = socket
        Log.i(TAG, "connecting $url (gen=$gen, attempt=$attempt)")
    }

    /** 必须持有 lock 时调用：清掉心跳、重连任务与旧 socket */
    private fun teardownLocked(closeSocket: Boolean) {
        generation.incrementAndGet()
        heartbeatTask?.cancel(false)
        heartbeatTask = null
        reconnectTask?.cancel(false)
        reconnectTask = null
        val old = webSocket
        webSocket = null
        if (closeSocket && old != null) {
            try {
                old.close(1000, "client closing")
            } catch (_: Throwable) {
                old.cancel()
            }
        }
    }

    private fun onSocketOpen(gen: Int, socket: WebSocket) {
        synchronized(lock) {
            if (gen != generation.get() || !shouldRun) {
                socket.close(1000, "stale")
                return
            }
            webSocket = socket
            reconnectAttempt = 0
            _status.value = SyncStatus.Connected
            startHeartbeatLocked(gen)
        }
        // 握手：携带本端当前状态，服务端据此收敛双端（离线期间本地可能已被点开）
        socket.send(SyncProtocol.helloMessage(stateProvider()))
        Log.i(TAG, "connected, hello sent")
    }

    private fun onSocketLost(gen: Int) {
        synchronized(lock) {
            if (gen != generation.get() || !shouldRun) return
            heartbeatTask?.cancel(false)
            heartbeatTask = null
            val dead = webSocket
            webSocket = null
            if (dead != null) runCatching { dead.cancel() }
            reconnectAttempt += 1
            val delay = backoffDelayMs(reconnectAttempt)
            _status.value = SyncStatus.Reconnecting(reconnectAttempt, delay)
            reconnectTask?.cancel(false)
            reconnectTask = scheduler.schedule({
                synchronized(lock) {
                    if (gen == generation.get() && shouldRun) openSocketLocked()
                }
            }, delay, TimeUnit.MILLISECONDS)
            Log.w(TAG, "socket lost, reconnect #$reconnectAttempt in ${delay}ms")
        }
    }

    /** 必须在持有 lock 时调用 */
    private fun startHeartbeatLocked(gen: Int) {
        heartbeatTask?.cancel(false)
        heartbeatTask = scheduler.scheduleAtFixedRate({
            synchronized(lock) {
                if (gen != generation.get() || !shouldRun) return@scheduleAtFixedRate
                webSocket?.send(SyncProtocol.pingMessage())
            }
        }, HEARTBEAT_INTERVAL_MS, HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    private inner class Listener(private val gen: Int) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = onSocketOpen(gen, webSocket)

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (gen != generation.get()) return
            val message = SyncProtocol.parseServerMessage(text) ?: return
            _incoming.tryEmit(message)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            // 服务端发起关闭：礼貌回握，随后 onClosed 会触发重连
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = onSocketLost(gen)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "socket failure: ${t.javaClass.simpleName}: ${t.message}")
            onSocketLost(gen)
        }
    }

    companion object {
        private const val TAG = "IslandWs"
        private const val CONNECT_TIMEOUT_MS = 8_000L
        private const val WRITE_TIMEOUT_MS = 8_000L
        private const val HEARTBEAT_INTERVAL_MS = 20_000L

        const val BASE_BACKOFF_MS = 500L
        const val MAX_BACKOFF_MS = 5_000L

        /** 指数退避：500, 1000, 2000, 4000, 5000, 5000 ... */
        fun backoffDelayMs(attempt: Int): Long {
            val exp = attempt.coerceIn(1, 16) - 1
            val raw = BASE_BACKOFF_MS shl exp
            return raw.coerceAtMost(MAX_BACKOFF_MS)
        }
    }
}
