package com.island.live.domain

/**
 * 灵动岛的唯一业务状态（进程内真源）。
 *
 * 只描述「应该展示什么」，不包含任何动画进度或像素几何：
 * 动画与窗口尺寸由悬浮窗层的 [com.island.live.overlay.IslandView] / IslandWindowController 负责，
 * 这样本地点击与远端同步到达时走的是同一条渲染路径。
 *
 * @param expanded true = 展开态（260dp × 70dp），false = 折叠态（130dp × 28dp）
 * @param title    展开态标题
 * @param subtitle 展开态副标题（状态文本）
 */
data class IslandState(
    val expanded: Boolean = false,
    val title: String = DEFAULT_TITLE,
    val subtitle: String = DEFAULT_SUBTITLE,
) {
    companion object {
        const val DEFAULT_TITLE = "夜曲 · 抖音热歌"
        const val DEFAULT_SUBTITLE = "SIM1 5G · 正在播放"
    }
}
