package com.island.live.domain

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** 同步链路状态，用于设置页展示。 */
sealed interface SyncStatus {
    /** 未启动 / 已主动断开 */
    data object Idle : SyncStatus

    /** 首次建连中 */
    data object Connecting : SyncStatus

    /** 已连接，心跳正常 */
    data object Connected : SyncStatus

    /** 断线重连中：第 [attempt] 次尝试，[delayMs] 毫秒后发起 */
    data class Reconnecting(val attempt: Int, val delayMs: Long) : SyncStatus
}

/** 服务端下发的消息（已从 JSON 解析为强类型）。 */
sealed interface ServerMessage {
    /** 广播的展开/折叠指令（来自另一端的点击，或服务端状态纠正） */
    data class Toggle(val expanded: Boolean, val from: String?) : ServerMessage

    /** 建连 / 握手的全量快照 */
    data class Sync(val expanded: Boolean, val clients: Int) : ServerMessage

    /** 服务端分配 id 并告知当前在线端数 */
    data class Hello(val id: String, val clients: Int, val expanded: Boolean?) : ServerMessage

    /** 心跳应答 */
    data class Pong(val ts: Long) : ServerMessage
}

/**
 * 同步传输层抽象：Android 端由 OkHttp WebSocket 实现。
 * 仓库层只依赖该接口，便于替换传输实现或接入单元测试。
 */
interface SyncManager {
    val status: StateFlow<SyncStatus>

    /** 远端下发的消息流（热流，无订阅者时丢弃回调） */
    val incoming: SharedFlow<ServerMessage>

    /** 建连握手时读取「本端当前状态」的回调，用于 hello 收敛双端状态 */
    var stateProvider: () -> Boolean

    /** 建立连接；重复以相同地址调用且已连接时为幂等操作 */
    fun connect(url: String)

    /** 主动断开并停止重连（与悬浮窗 Service.onDestroy 绑定） */
    fun disconnect()

    /** 广播本端状态；返回是否成功写入 socket */
    fun sendState(expanded: Boolean): Boolean
}
