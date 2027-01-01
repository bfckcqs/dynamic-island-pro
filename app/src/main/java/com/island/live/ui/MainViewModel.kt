package com.island.live.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.island.live.core.OverlayPermission
import com.island.live.core.ServiceLocator
import com.island.live.core.WsUrl
import com.island.live.domain.IslandRepository
import com.island.live.overlay.IslandOverlayService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * 设置页 ViewModel（MVVM）：
 * - 输入框草稿地址与已保存地址分离，避免编辑时被仓库流回写打断；
 * - 只调用 Repository / Service 的公开方法，不直接碰 WindowManager；
 * - 权限状态在 onResume 时由 Activity 触发 [refreshPermission] 复检（用户从系统设置页返回）。
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val appContext: Application = app
    private val prefs = ServiceLocator.prefs(appContext)
    private val repository: IslandRepository = ServiceLocator.repository(appContext)

    private val urlDraft = MutableStateFlow(prefs.wsUrl)
    private val overlayGranted = MutableStateFlow(OverlayPermission.canDrawOverlays(appContext))

    val uiState: StateFlow<MainUiState> = combine(
        urlDraft,
        repository.state,
        repository.syncStatus,
        repository.serviceRunning,
        overlayGranted,
    ) { url, state, sync, running, granted ->
        MainUiState(
            wsUrl = url,
            wsUrlLoopback = WsUrl.isLoopback(WsUrl.normalize(url)),
            expanded = state.expanded,
            syncStatus = sync,
            serviceRunning = running,
            overlayGranted = granted,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(2_000),
        initialValue = currentSnapshot(),
    )

    private fun currentSnapshot(): MainUiState = MainUiState(
        wsUrl = urlDraft.value,
        wsUrlLoopback = WsUrl.isLoopback(WsUrl.normalize(urlDraft.value)),
        expanded = repository.state.value.expanded,
        syncStatus = repository.syncStatus.value,
        serviceRunning = repository.serviceRunning.value,
        overlayGranted = overlayGranted.value,
    )

    fun onUrlChanged(value: String) {
        urlDraft.value = value
    }

    /** 规范化并持久化地址；若悬浮窗正在运行，立即按新地址重连 */
    fun saveUrl(): String {
        val normalized = WsUrl.normalize(urlDraft.value)
        urlDraft.value = normalized
        prefs.wsUrl = normalized
        if (repository.serviceRunning.value) {
            repository.connectSync(normalized)
        }
        return normalized
    }

    fun startIsland() {
        val granted = OverlayPermission.canDrawOverlays(appContext)
        overlayGranted.value = granted
        if (granted) IslandOverlayService.start(appContext)
    }

    fun stopIsland() {
        IslandOverlayService.stop(appContext)
    }

    /** 本地切换并广播；悬浮窗在运行时另一端会同步做形变动画 */
    fun toggleIsland() {
        repository.toggle()
    }

    fun refreshPermission() {
        overlayGranted.value = OverlayPermission.canDrawOverlays(appContext)
    }

    fun currentWsUrl(): String = prefs.wsUrl
}
