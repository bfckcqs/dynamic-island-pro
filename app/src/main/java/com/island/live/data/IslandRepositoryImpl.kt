package com.island.live.data

import com.island.live.domain.IslandRepository
import com.island.live.domain.IslandState
import com.island.live.domain.ServerMessage
import com.island.live.domain.SyncStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 仓库实现：把「本地交互」「远端同步」「传输状态」收敛为一份 StateFlow。
 *
 * 回声抑制：
 * - [toggle] / [setExpanded]（broadcast = true）→ 改本地 + 调 sync.sendState 广播；
 * - 远端消息 → [applyRemote] 只改本地，绝不回发；
 * - 服务端广播本身不会回送给发送方，即便回送，applyRemote 发现状态相同也会直接返回，双重保险。
 */
class IslandRepositoryImpl(private val sync: IslandWebSocketManager) : IslandRepository {

    private val _state = MutableStateFlow(IslandState())
    private val _serviceRunning = MutableStateFlow(false)

    override val state: StateFlow<IslandState> = _state.asStateFlow()
    override val syncStatus: StateFlow<SyncStatus> = sync.status
    override val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        // 传输层握手时读取本端状态（弱耦合：避免 SyncManager 反向依赖仓库）
        sync.stateProvider = { _state.value.expanded }
        scope.launch {
            sync.incoming.collect { message ->
                when (message) {
                    is ServerMessage.Toggle -> applyRemote(message.expanded)
                    is ServerMessage.Sync -> applyRemote(message.expanded)
                    is ServerMessage.Hello -> message.expanded?.let(::applyRemote)
                    is ServerMessage.Pong -> Unit
                }
            }
        }
    }

    override fun toggle() = setExpanded(!_state.value.expanded, broadcast = true)

    override fun setExpanded(expanded: Boolean, broadcast: Boolean) {
        val changed = _state.value.expanded != expanded
        if (changed) _state.update { it.copy(expanded = expanded) }
        if (broadcast && changed) sync.sendState(expanded)
    }

    override fun connectSync(url: String) = sync.connect(url)

    override fun disconnectSync() = sync.disconnect()

    override fun setServiceRunning(running: Boolean) {
        _serviceRunning.value = running
    }

    /** 远端同步落地：只改本地，不回发 */
    private fun applyRemote(expanded: Boolean) {
        if (_state.value.expanded == expanded) return
        _state.update { it.copy(expanded = expanded) }
    }
}
