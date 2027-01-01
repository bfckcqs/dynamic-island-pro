package com.island.live.ui

import com.island.live.domain.SyncStatus

/** 设置页 UI 状态（不可变，由 MainViewModel 组合仓库状态 / 草稿地址 / 权限状态得到）。 */
data class MainUiState(
    val wsUrl: String = "",
    val wsUrlLoopback: Boolean = false,
    val expanded: Boolean = false,
    val syncStatus: SyncStatus = SyncStatus.Idle,
    val serviceRunning: Boolean = false,
    val overlayGranted: Boolean = false,
)
