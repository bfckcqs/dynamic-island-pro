package com.island.live.core

import android.content.Context
import android.content.SharedPreferences

/**
 * 轻量偏好存储：同步服务地址、原生模糊开关、窗口位置记忆。
 * 所有读写都在主线程 / 服务线程同步完成（SharedPreferences 内存缓存，apply 异步落盘），开销可忽略。
 */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("island_prefs", Context.MODE_PRIVATE)

    /** 同步服务地址；默认值是可编辑的局域网占位地址，禁止硬编码 127.0.0.1 */
    var wsUrl: String
        get() = sp.getString(KEY_WS_URL, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_WS_URL
        set(value) = sp.edit().putString(KEY_WS_URL, value).apply()

    /**
     * Android 12+ 跨窗口毛玻璃（FLAG_BLUR_BEHIND）。**默认关闭**：
     * 实测在 API 35 模拟器上，OVERLAY 窗口开启 BLUR_BEHIND 会把窗口背后整块屏幕内容都模糊掉，
     * 而不是只模糊胶囊区域，视觉上像给整个桌面加了高斯模糊，因此默认改用自绘渐变玻璃；
     * 个别 ROM 若对 blur region 支持良好，可自行改为 true 体验原生模糊。
     */
    var blurEnabled: Boolean
        get() = sp.getBoolean(KEY_BLUR, false)
        set(value) = sp.edit().putBoolean(KEY_BLUR, value).apply()

    /** 上次拖拽后的顶边位置（px）；null 表示使用默认位置（状态栏下方居中） */
    var lastTopY: Int
        get() = sp.getInt(KEY_TOP_Y, -1)
        set(value) = sp.edit().putInt(KEY_TOP_Y, value).apply()

    companion object {
        const val DEFAULT_WS_URL = "ws://192.168.1.100:8080"

        private const val KEY_WS_URL = "ws_url"
        private const val KEY_BLUR = "blur_enabled"
        private const val KEY_TOP_Y = "last_top_y"
    }
}
