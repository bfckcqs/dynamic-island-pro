package com.island.live.ui

import android.content.Context
import android.os.Bundle
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.island.live.R
import com.island.live.core.OverlayPermission
import com.island.live.domain.SyncStatus
import kotlinx.coroutines.launch

/**
 * 设置页（View 层）：
 * ① 悬浮窗权限引导（SYSTEM_ALERT_WINDOW → ACTION_MANAGE_OVERLAY_PERMISSION）
 * ② 同步服务地址配置（局域网 IP，持久化，保存即重连）
 * ③ 灵动岛启停与展开/折叠测试
 * 页面只做渲染与事件转发，所有状态来自 MainViewModel。
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private lateinit var tvPermission: TextView
    private lateinit var btnPermission: Button
    private lateinit var etWsUrl: EditText
    private lateinit var tvLoopbackWarning: TextView
    private lateinit var btnSave: Button
    private lateinit var tvConnection: TextView
    private lateinit var tvState: TextView
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnToggle: Button

    private var urlInitialized = false

    /** 从系统「显示在其他应用上层」页面返回后立刻复检权限 */
    private val overlayLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.refreshPermission()
    }

    /** Android 13+ 通知权限（可选，拒绝也不影响悬浮窗与同步） */
    private val notificationLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        bindActions()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect(::render)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermission()
    }

    private fun bindViews() {
        tvPermission = findViewById(R.id.tv_permission)
        btnPermission = findViewById(R.id.btn_permission)
        etWsUrl = findViewById(R.id.et_ws_url)
        tvLoopbackWarning = findViewById(R.id.tv_loopback_warning)
        btnSave = findViewById(R.id.btn_save)
        tvConnection = findViewById(R.id.tv_connection)
        tvState = findViewById(R.id.tv_state)
        btnStart = findViewById(R.id.btn_start)
        btnStop = findViewById(R.id.btn_stop)
        btnToggle = findViewById(R.id.btn_toggle)
    }

    private fun bindActions() {
        btnPermission.setOnClickListener {
            try {
                overlayLauncher.launch(OverlayPermission.overlaySettingsIntent(this))
            } catch (_: Exception) {
                OverlayPermission.openSettings(this)
            }
        }

        etWsUrl.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) hideKeyboard()
        }
        // 输入即同步草稿到 ViewModel，「保存并重连」拿到的才是用户刚输入的内容
        etWsUrl.doAfterTextChanged { text ->
            viewModel.onUrlChanged(text?.toString().orEmpty())
        }

        btnSave.setOnClickListener {
            hideKeyboard()
            etWsUrl.clearFocus()
            val saved = viewModel.saveUrl()
            etWsUrl.setText(saved)
            etWsUrl.setSelection(saved.length)
            toast(if (viewModel.uiState.value.serviceRunning) "已保存，正在按新地址重连" else "已保存，启动灵动岛后生效")
        }

        btnStart.setOnClickListener {
            if (!OverlayPermission.canDrawOverlays(this)) {
                toast("请先授予「显示在其他应用上层」权限")
                try {
                    overlayLauncher.launch(OverlayPermission.overlaySettingsIntent(this))
                } catch (_: Exception) {
                    OverlayPermission.openSettings(this)
                }
                return@setOnClickListener
            }
            if (OverlayPermission.needsNotificationPermission(this)) {
                notificationLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            viewModel.startIsland()
        }

        btnStop.setOnClickListener { viewModel.stopIsland() }
        btnToggle.setOnClickListener { viewModel.toggleIsland() }
    }

    private fun render(state: MainUiState) {
        // ① 权限
        if (state.overlayGranted) {
            tvPermission.text = "已授予 ✓  灵动岛可以显示在其他应用上层"
            tvPermission.setTextColor(color(R.color.status_ok))
            btnPermission.text = "重新进入系统授权页"
        } else {
            tvPermission.text = "未授予 ✗  无法创建全局悬浮窗"
            tvPermission.setTextColor(color(R.color.status_err))
            btnPermission.text = "去授权「显示在其他应用上层」"
        }

        // ② 同步地址
        if (!urlInitialized) {
            urlInitialized = true
            etWsUrl.setText(state.wsUrl)
            etWsUrl.setSelection(state.wsUrl.length)
        } else if (!etWsUrl.hasFocus()) {
            val current = etWsUrl.text?.toString().orEmpty()
            if (current != state.wsUrl) {
                etWsUrl.setText(state.wsUrl)
                etWsUrl.setSelection(state.wsUrl.length)
            }
        }
        tvLoopbackWarning.visibility = if (state.wsUrlLoopback) TextView.VISIBLE else TextView.GONE

        tvConnection.text = when (val sync = state.syncStatus) {
            SyncStatus.Idle ->
                if (state.serviceRunning) "同步状态：等待连接…" else "同步状态：未启动（先启动灵动岛）"
            SyncStatus.Connecting -> "同步状态：正在连接 ${state.wsUrl} …"
            SyncStatus.Connected -> "同步状态：已连接 ✓  ${state.wsUrl}"
            is SyncStatus.Reconnecting -> "同步状态：重连中（第 ${sync.attempt} 次，${sync.delayMs} ms 后）"
        }
        tvConnection.setTextColor(
            when (state.syncStatus) {
                SyncStatus.Connected -> color(R.color.status_ok)
                is SyncStatus.Reconnecting -> color(R.color.status_warn)
                else -> color(R.color.text_secondary)
            }
        )

        // ③ 灵动岛
        val size = if (state.expanded) "展开 · 260dp × 70dp" else "折叠 · 130dp × 28dp"
        val running = if (state.serviceRunning) "悬浮窗运行中" else "悬浮窗未启动"
        tvState.text = "当前状态：$size\n$running"
        btnStart.text = if (state.serviceRunning) "重启灵动岛" else "启动灵动岛"
        btnStop.isEnabled = state.serviceRunning
        btnStop.alpha = if (state.serviceRunning) 1f else 0.45f
    }

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(etWsUrl.windowToken, 0)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
