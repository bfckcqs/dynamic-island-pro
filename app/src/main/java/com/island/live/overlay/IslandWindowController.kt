package com.island.live.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import com.island.live.core.Prefs
import com.island.live.domain.IslandRepository
import com.island.live.domain.IslandState
import kotlin.math.roundToInt

/**
 * 悬浮窗窗口控制器：把 IslandView 的「展开进度 / 手势」翻译成 WindowManager 的几何与位置。
 *
 * 核心策略：
 * - 窗口尺寸严格跟随当前内容尺寸（折叠 130×28dp ↔ 展开 260×70dp 之间插值），窗口外没有任何透明可点区域；
 * - 三档水平锚点：CENTER（默认顶部居中）/ LEFT / RIGHT（拖拽后贴边吸附，展开时从贴边侧向外生长）；
 * - 垂直位置 = 状态栏 + 挖孔安全区以下 6dp，绝不遮挡刘海与状态栏；允许纵向拖动但限制在屏幕内；
 * - 所有 WindowManager 调用都做了 try/catch 与 attached 判空，防止权限被系统收回 / 窗口被移除时崩溃。
 */
class IslandWindowController(
    private val context: Context,
    private val repository: IslandRepository,
    private val prefs: Prefs,
) : IslandView.Callbacks {

    private enum class Anchor { CENTER, LEFT, RIGHT, FREE }

    private val windowManager: WindowManager = context.getSystemService(WindowManager::class.java)
    private val view = IslandView(context).apply { callbacks = this@IslandWindowController }
    private val density: Float = context.resources.displayMetrics.density

    private fun dp(value: Float): Float = value * density

    private val params = WindowManager.LayoutParams().apply {
        type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        format = PixelFormat.TRANSLUCENT
        // 不抢焦点（不拦截输入法/返回键）；外部区域不拦截（不误触）；接收 ACTION_OUTSIDE 以实现「点击外部收起」
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        gravity = Gravity.TOP or Gravity.START
        when {
            Build.VERSION.SDK_INT >= 30 ->
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            Build.VERSION.SDK_INT >= 28 ->
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private var attached = false
    private var renderedOnce = false
    private var blurApplied = false

    private var screenW = 1
    private var screenH = 1
    private var safeTop = 0
    private var defaultTopY = 0f

    private var centerX = 0f
    private var topY = 0f
    private var anchor = Anchor.CENTER
    private var currentW = 0
    private var currentH = 0

    private var snapAnimator: ValueAnimator? = null

    // ------------------------------------------------------------------ 挂载 / 卸载

    /** 添加悬浮窗；返回是否成功（权限被拒 / ROM 限制时返回 false，由 Service 自行收尾） */
    fun attach(): Boolean {
        if (attached) return true
        measureScreen()
        currentW = view.collapsedWidth.roundToInt()
        currentH = view.collapsedHeight.roundToInt()
        anchor = Anchor.CENTER
        centerX = screenW / 2f
        topY = defaultTopY
        val savedTop = prefs.lastTopY
        if (savedTop >= safeTop) {
            topY = savedTop.toFloat().coerceAtMost((screenH - currentH).coerceAtLeast(safeTop).toFloat())
        }
        applyGeometryToParams()
        if (!addViewWithFallback()) return false
        attached = true
        return true
    }

    /** 移除悬浮窗并释放动画；可重复调用 */
    fun detach() {
        snapAnimator?.cancel()
        snapAnimator = null
        view.callbacks = null
        if (attached) {
            attached = false
            try {
                windowManager.removeViewImmediate(view)
            } catch (t: Throwable) {
                Log.w(TAG, "removeViewIgnored: ${t.message}")
            }
        }
        renderedOnce = false
    }

    val isAttached: Boolean get() = attached

    /** 把仓库的最新状态渲染到悬浮窗（首帧不播动画，之后走弹性形变） */
    fun render(state: IslandState) {
        if (!attached) return
        view.bind(state)
        val animated = renderedOnce
        renderedOnce = true
        view.setExpanded(state.expanded, animated)
    }

    fun onConfigurationChanged() {
        if (!attached) return
        measureScreen()
        placeByAnchor()
        clampPosition()
        topY = topY.coerceIn(safeTop.toFloat(), (screenH - currentH).coerceAtLeast(safeTop).toFloat())
        applyGeometryToParams()
        relayout()
    }

    // ------------------------------------------------------------------ 窗口几何

    private fun measureScreen() {
        val bounds = screenBounds()
        screenW = bounds.width().coerceAtLeast(1)
        screenH = bounds.height().coerceAtLeast(1)
        safeTop = computeSafeTop()
        defaultTopY = safeTop + dp(6f)
    }

    @Suppress("DEPRECATION")
    private fun screenBounds(): Rect {
        if (Build.VERSION.SDK_INT >= 30) return windowManager.currentWindowMetrics.bounds
        val real = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(real)
        return Rect(0, 0, real.widthPixels, real.heightPixels)
    }

    private fun computeSafeTop(): Int {
        if (Build.VERSION.SDK_INT >= 30) {
            val insets = windowManager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
            return insets.top
        }
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(24f).toInt()
    }

    private fun edgeMargin(): Float = dp(6f)

    private fun placeByAnchor() {
        when (anchor) {
            Anchor.CENTER -> centerX = screenW / 2f
            Anchor.LEFT -> centerX = edgeMargin() + currentW / 2f
            Anchor.RIGHT -> centerX = screenW - edgeMargin() - currentW / 2f
            Anchor.FREE -> Unit
        }
    }

    private fun clampPosition() {
        centerX = centerX.coerceIn(currentW / 2f, (screenW - currentW / 2f).coerceAtLeast(currentW / 2f))
        topY = topY.coerceIn(safeTop.toFloat(), (screenH - currentH).coerceAtLeast(safeTop).toFloat())
    }

    private fun applyGeometryToParams() {
        params.width = currentW
        params.height = currentH
        params.x = (centerX - currentW / 2f).roundToInt()
            .coerceIn(0, (screenW - currentW).coerceAtLeast(0))
        params.y = topY.roundToInt()
            .coerceIn(safeTop, (screenH - currentH).coerceAtLeast(safeTop))
    }

    private fun relayout() {
        if (!attached) return
        try {
            windowManager.updateViewLayout(view, params)
        } catch (t: Throwable) {
            Log.w(TAG, "updateViewLayout failed: ${t.message}")
        }
    }

    // ------------------------------------------------------------------ 形变回调

    override fun onMorph(fraction: Float) {
        if (!attached) return
        // 几何只接受 [0, 1.04]：展开时保留 4% 果冻过冲，收起时不允许比 130dp 更小
        val f = fraction.coerceIn(0f, 1.04f)
        val w = lerp(view.collapsedWidth, view.expandedWidth, f).roundToInt().coerceAtLeast(view.collapsedWidth.roundToInt())
        val h = lerp(view.collapsedHeight, view.expandedHeight, f).roundToInt().coerceAtLeast(view.collapsedHeight.roundToInt())
        if (w == currentW && h == currentH) return
        currentW = w
        currentH = h
        placeByAnchor()
        clampPosition()
        applyGeometryToParams()
        relayout()
    }

    // ------------------------------------------------------------------ 手势回调

    override fun onTap() {
        repository.toggle()
    }

    override fun onOutsideTouch() {
        if (repository.state.value.expanded) {
            repository.setExpanded(false, broadcast = true)
        }
    }

    override fun onLongPressReset() {
        val wasExpanded = repository.state.value.expanded
        if (wasExpanded) repository.setExpanded(false, broadcast = true)
        prefs.lastTopY = -1
        animateTo(screenW / 2f, defaultTopY, Anchor.CENTER, 460L)
    }

    override fun onSwipeUp() {
        if (repository.state.value.expanded) {
            repository.setExpanded(false, broadcast = true)
        }
    }

    override fun onDragStart() {
        snapAnimator?.cancel()
        snapAnimator = null
        if (anchor != Anchor.FREE) {
            centerX = params.x + currentW / 2f
            anchor = Anchor.FREE
        }
    }

    override fun onDragBy(dx: Float, dy: Float) {
        centerX += dx
        topY += dy
        clampPosition()
        applyGeometryToParams()
        relayout()
    }

    override fun onDragEnd() {
        val leftSide = centerX < screenW / 2f
        val targetCenter = if (leftSide) edgeMargin() + currentW / 2f else screenW - edgeMargin() - currentW / 2f
        val targetAnchor = if (leftSide) Anchor.LEFT else Anchor.RIGHT
        prefs.lastTopY = topY.roundToInt()
        animateTo(targetCenter, topY, targetAnchor, 420L)
    }

    /** 带果冻回弹的位置动画：用于贴边吸附与长按复位 */
    private fun animateTo(targetCenterX: Float, targetTopY: Float, targetAnchor: Anchor, durationMs: Long) {
        snapAnimator?.cancel()
        val startX = centerX
        val startY = topY
        snapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = JellyInterpolator(damping = 0.74f, omega = 13f)
            addUpdateListener { animator ->
                val p = animator.animatedValue as Float
                centerX = startX + (targetCenterX - startX) * p
                topY = startY + (targetTopY - startY) * p
                clampPosition()
                applyGeometryToParams()
                relayout()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (snapAnimator === animation) {
                        anchor = targetAnchor
                        centerX = targetCenterX
                        topY = targetTopY
                        clampPosition()
                        applyGeometryToParams()
                        relayout()
                    }
                }
            })
            start()
        }
    }

    // ------------------------------------------------------------------ 窗口添加：模糊优先，失败降级

    private fun addViewWithFallback(): Boolean {
        if (Build.VERSION.SDK_INT >= 31 && prefs.blurEnabled) {
            try {
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                params.blurBehindRadius = dp(20f).toInt()
                windowManager.addView(view, params)
                blurApplied = true
                Log.i(TAG, "overlay attached with blur radius=${params.blurBehindRadius}px")
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "blur behind unavailable, fallback to gradient glass: ${t.message}")
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                params.blurBehindRadius = 0
                blurApplied = false
            }
        }
        return try {
            windowManager.addView(view, params)
            blurApplied = false
            Log.i(TAG, "overlay attached (gradient glass)")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "addView failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    companion object {
        private const val TAG = "IslandWindow"

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
    }
}
