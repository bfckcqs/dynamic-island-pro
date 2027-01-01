package com.island.live.domain

import kotlinx.coroutines.flow.StateFlow

/**
 * 灵动岛仓库：进程内唯一真源（MVVM 的 Model 层对 ViewModel / View 暴露的接口）。
 *
 * 约定：
 * - 本地交互调用 [toggle] / [setExpanded]（默认 broadcast = true，立即向服务端广播）；
 * - 远端同步消息只更新本地状态，**不再回发**，避免 A→B→A 回声死循环；
 * - 悬浮窗 Service 与设置页 Activity 共享同一份仓库实例（见 ServiceLocator）。
 */
interface IslandRepository {
    val state: StateFlow<IslandState>
    val syncStatus: StateFlow<SyncStatus>

    /** 前台悬浮窗服务是否正在运行（由 Service onCreate / onDestroy 维护） */
    val serviceRunning: StateFlow<Boolean>

    /** 本地切换展开 / 折叠，并向对端广播 */
    fun toggle()

    /** 设置展开状态；[broadcast] = false 时只改本地（用于远端同步落地） */
    fun setExpanded(expanded: Boolean, broadcast: Boolean = true)

    /** 启动同步链路（悬浮窗 Service.onCreate 调用） */
    fun connectSync(url: String)

    /** 断开同步链路并释放重连任务（悬浮窗 Service.onDestroy 调用） */
    fun disconnectSync()

    fun setServiceRunning(running: Boolean)
}
