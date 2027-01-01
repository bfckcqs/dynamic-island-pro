package com.island.live.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.island.live.domain.IslandState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 灵动岛自绘 View（Canvas + 属性动画，不依赖 Compose / XML 布局）。
 *
 * 尺寸规格（与 Web 端严格一致）：
 * - 折叠态：130dp × 28dp，圆角 14dp（999px 胶囊）
 * - 展开态：260dp × 70dp，圆角 19.5dp
 *
 * 职责边界：
 * - 只负责「画」与「手势识别」，不持有任何业务状态；
 * - 展开 / 折叠动画由本类驱动（[setExpanded]），每帧通过 [Callbacks.onMorph] 通知控制器
 *   把窗口 LayoutParams 同步改成当前几何尺寸，避免透明区域吞触摸、也避免内容被窗口裁切；
 * - 点击 / 外部触摸 / 长按 / 上滑 / 拖拽等语义通过 [Callbacks] 抛给 IslandWindowController，
 *   最终统一落到 Repository（单真源），本地操作与远端同步走同一条渲染链路。
 */
class IslandView(context: Context) : View(context) {

    interface Callbacks {
        /** 单击（非拖拽、非长按） */
        fun onTap()

        /** 展开态下点击了窗口外部 */
        fun onOutsideTouch()

        /** 长按：收起并复位到顶部居中 */
        fun onLongPressReset()

        /** 快速上滑：收起 */
        fun onSwipeUp()

        fun onDragStart()
        fun onDragBy(dx: Float, dy: Float)
        fun onDragEnd()

        /** 展开进度变化：0 = 完全折叠，1 = 完全展开（弹性过冲时最高约 1.04） */
        fun onMorph(fraction: Float)
    }

    var callbacks: Callbacks? = null

    // ------------------------------------------------------------------ 尺寸常量（dp）

    private val density: Float = resources.displayMetrics.density

    private fun dp(value: Float): Float = value * density

    /** 文字用 sp，跟随系统字体缩放；用 TypedValue 统一换算，避免直接读取已废弃的 scaledDensity 字段 */
    private fun sp(value: Float): Float =
        android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    val collapsedWidth: Float = dp(130f)
    val collapsedHeight: Float = dp(28f)
    val expandedWidth: Float = dp(260f)
    val expandedHeight: Float = dp(70f)
    private val collapsedRadius: Float = dp(14f) // 28dp 高胶囊 → 半径 14dp = 999px 视觉
    private val expandedRadius: Float = dp(19.5f)

    // ------------------------------------------------------------------ 动画状态

    /** 当前展开进度（可能因弹簧过冲短暂 > 1 或 < 0） */
    private var fraction: Float = 0f
    private var targetExpanded: Boolean = false
    private var hasTarget: Boolean = false
    private var morphAnimator: ValueAnimator? = null

    /** 按压缩放进度：0 = 正常，1 = 完全按下（缩放到 0.945） */
    private var press: Float = 0f
    private var pressAnimator: ValueAnimator? = null

    private var animating: Boolean = false

    // ------------------------------------------------------------------ 展示数据

    private var titleText: String = IslandState.DEFAULT_TITLE
    private var subtitleText: String = IslandState.DEFAULT_SUBTITLE
    private var titleLayout: CharSequence? = null
    private var titleLayoutKey: Pair<String, Int>? = null
    private var subtitleLayout: CharSequence? = null
    private var subtitleLayoutKey: Pair<String, Int>? = null

    // ------------------------------------------------------------------ 画笔（全部预分配，onDraw 零 Paint 分配）

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val simPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10.5f)
        color = 0xFFF4F4F8.toInt()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(12f)
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(9.5f)
        color = 0xFFA9A9B8.toInt()
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, 0f, dp(14f), dp(14f),
            intArrayOf(0xFF6AD9FF.toInt(), 0xFF2F7BFF.toInt()),
            null, Shader.TileMode.CLAMP
        )
    }
    private val badgeBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
    }
    private val noteWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val noteCyan = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF25F4EE.toInt() }
    private val notePink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFE2C55.toInt() }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            0f, 0f, dp(11f),
            intArrayOf(0x99FE2C55.toInt(), 0x40FE2C55, 0x00FE2C55),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
    }

    private val coverSize: Float = dp(46f)
    private val coverPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, 0f, coverSize, coverSize,
            intArrayOf(0xFFFE2C55.toInt(), 0xFF7C3AED.toInt(), 0xFF25F4EE.toInt()),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
    }
    private val coverGlossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, 0f, 0f, coverSize,
            intArrayOf(0x40FFFFFF, 0x0AFFFFFF, 0x00000000),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
    }
    private val coverBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = 0x33FFFFFF
    }

    private val barsTotalWidth: Float = dp(35.5f) // 6 根 × 3dp + 5 × 3.5dp
    private val barsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, 0f, barsTotalWidth, 0f,
            intArrayOf(0xFF25F4EE.toInt(), 0xFFFE2C55.toInt()),
            null, Shader.TileMode.CLAMP
        )
    }

    private val pillPath = Path()
    private val notePath = Path()
    private val tempPath = Path()
    private val tempMatrix = Matrix()
    private val tempRect = RectF()

    private var bgShaderHeight: Float = -1f

    // ------------------------------------------------------------------ 对外 API

    fun bind(state: IslandState) {
        if (titleText != state.title) {
            titleText = state.title
            titleLayoutKey = null
        }
        if (subtitleText != state.subtitle) {
            subtitleText = state.subtitle
            subtitleLayoutKey = null
        }
    }

    /**
     * 设置展开 / 折叠目标。
     * @param animated false 用于首帧绑定或服务重建窗口时的瞬时定位
     */
    fun setExpanded(expanded: Boolean, animated: Boolean) {
        if (hasTarget && targetExpanded == expanded) return
        hasTarget = true
        targetExpanded = expanded
        morphAnimator?.cancel()
        val target = if (expanded) 1f else 0f
        if (!animated || !isAttachedToWindow) {
            fraction = target
            callbacks?.onMorph(fraction)
            invalidate()
            return
        }
        morphAnimator = ValueAnimator.ofFloat(fraction, target).apply {
            duration = if (expanded) 560L else 460L
            interpolator = JellyInterpolator(damping = 0.68f, omega = 14f)
            addUpdateListener { animator ->
                fraction = animator.animatedValue as Float
                callbacks?.onMorph(fraction)
                invalidate()
            }
            start()
        }
    }

    /** 当前是否处于展开目标（供控制器判断是否响应外部点击） */
    val isExpandedTarget: Boolean get() = targetExpanded

    // ------------------------------------------------------------------ 生命周期

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animating = true
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        animating = false
        morphAnimator?.cancel()
        morphAnimator = null
        pressAnimator?.cancel()
        pressAnimator = null
        removeCallbacks(longPressRunnable)
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------ 绘制

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.uptimeMillis()
        val tc = fraction.coerceIn(0f, 1f)
        val radius = lerp(collapsedRadius, expandedRadius, tc)
        val pressed = press.coerceIn(-0.3f, 1.05f)
        val scale = 1f - PRESS_SCALE * pressed

        ensureBackgroundShader(h)

        pillPath.reset()
        pillPath.addRoundRect(0f, 0f, w, h, radius, radius, Path.Direction.CW)

        canvas.save()
        canvas.scale(scale, scale, w / 2f, h / 2f)

        // 半透明黑底（原生模糊不可用时依然保持轻盈的玻璃质感）
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, bgPaint)

        // 内容裁剪在胶囊内部，形变中间帧不溢出
        val clipSave = canvas.save()
        canvas.clipPath(pillPath)

        val collapsedAlpha = (1f - tc * 2.2f).coerceIn(0f, 1f)
        if (collapsedAlpha > 0.01f) drawCollapsedContent(canvas, w, collapsedAlpha, now)
        if (tc > 0.02f) drawExpandedContent(canvas, w, h, tc, now)

        canvas.restoreToCount(clipSave)

        // 顶部高光描边：模拟玻璃边缘受光
        val inset = dp(0.5f)
        val innerRadius = (radius - inset).coerceAtLeast(0f)
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, innerRadius, innerRadius, borderPaint)

        canvas.restore()

        if (animating) postInvalidateOnAnimation()
    }

    private fun ensureBackgroundShader(h: Float) {
        if (abs(bgShaderHeight - h) < 0.5f) return
        bgShaderHeight = h
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(0xF016171D.toInt(), 0xE608080B.toInt()),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        borderPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(0x4DFFFFFF, 0x1AFFFFFF, 0x0AFFFFFF),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
    }

    // ------------------------------------------------------------------ 折叠态内容

    private fun drawCollapsedContent(canvas: Canvas, w: Float, alpha: Float, now: Long) {
        val cy = collapsedHeight / 2f
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()

        // 左侧圆角状态图标：14dp 蓝青渐变圆角方 + 三根信号柱
        val badge = dp(14f)
        val bx = dp(7f)
        val by = cy - badge / 2f
        badgePaint.alpha = a
        canvas.save()
        canvas.translate(bx, by)
        canvas.drawRoundRect(0f, 0f, badge, badge, dp(4.6f), dp(4.6f), badgePaint)
        badgeBarPaint.alpha = a
        val barW = dp(1.5f)
        val barGap = dp(1.5f)
        val baseY = badge * 0.75f
        val startX = (badge - (barW * 3f + barGap * 2f)) / 2f
        val heights = floatArrayOf(dp(3.0f), dp(4.8f), dp(6.6f))
        for (i in 0..2) {
            val x = startX + i * (barW + barGap)
            canvas.drawRoundRect(x, baseY - heights[i], x + barW, baseY, barW / 2f, barW / 2f, badgeBarPaint)
        }
        canvas.restore()

        // 文本 SIM1 5G
        simPaint.alpha = a
        val textBaseline = cy - (simPaint.descent() + simPaint.ascent()) / 2f
        canvas.drawText(SIM_LABEL, dp(25.5f), textBaseline, simPaint)

        // 右侧抖音风格音符：呼吸灯（缩放 + 透明度 + 光晕），周期 1.6s
        val breath = 0.5f - 0.5f * cos((now % BREATH_PERIOD_MS).toFloat() / BREATH_PERIOD_MS * TWO_PI)
        val pulseScale = 0.95f + 0.11f * breath
        val iconSize = dp(15f) * pulseScale
        val noteCx = w - dp(7f) - dp(7.5f)
        val noteCy = cy
        drawNote(canvas, noteCx, noteCy, iconSize, alpha * (0.74f + 0.26f * breath), glow = true)
    }

    // ------------------------------------------------------------------ 展开态内容

    private fun drawExpandedContent(canvas: Canvas, w: Float, h: Float, t: Float, now: Long) {
        val cy = h / 2f
        // 分阶段淡入：封面先出现，文字与波形稍后跟上，中间帧不挤成一团
        val coverAlpha = ((t - 0.22f) / 0.52f).coerceIn(0f, 1f)
        val textAlpha = ((t - 0.50f) / 0.50f).coerceIn(0f, 1f)
        val barsAlpha = ((t - 0.56f) / 0.44f).coerceIn(0f, 1f)

        // 1. 封面 46dp 圆角矩形：抖音渐变 + 顶部高光 + 内描边 + 白色音符
        val coverX = dp(12f)
        val coverY = cy - coverSize / 2f
        if (coverAlpha > 0.01f) {
            val ease = 1f - (1f - coverAlpha) * (1f - coverAlpha)
            val s = 0.86f + 0.14f * ease
            val cxs = coverX + coverSize / 2f
            val cys = coverY + coverSize / 2f
            canvas.save()
            canvas.scale(s, s, cxs, cys)
            canvas.translate(coverX, coverY)
            coverPaint.alpha = (coverAlpha * 255f).toInt()
            canvas.drawRoundRect(0f, 0f, coverSize, coverSize, dp(12f), dp(12f), coverPaint)
            coverGlossPaint.alpha = (coverAlpha * 255f).toInt()
            canvas.drawRoundRect(0f, 0f, coverSize, coverSize, dp(12f), dp(12f), coverGlossPaint)
            coverBorderPaint.alpha = (coverAlpha * 255f).toInt()
            canvas.drawRoundRect(dp(0.5f), dp(0.5f), coverSize - dp(0.5f), coverSize - dp(0.5f), dp(11.5f), dp(11.5f), coverBorderPaint)
            drawNote(canvas, coverSize / 2f, coverSize / 2f, dp(20f), coverAlpha * 0.94f, glow = false)
            canvas.restore()
        }

        // 2. 标题 / 状态文本
        val barsX = w - dp(12f) - barsTotalWidth
        val textX = coverX + coverSize + dp(10f)
        val maxTextWidth = (barsX - dp(8f) - textX).coerceAtLeast(0f)
        if (textAlpha > 0.01f && maxTextWidth > dp(16f)) {
            val ta = (textAlpha * 255f).toInt()
            titlePaint.alpha = ta
            subtitlePaint.alpha = ta
            val title = ellipsizeTitle(maxTextWidth)
            canvas.drawText(title, 0, title.length, textX, cy - dp(2.5f), titlePaint)
            val subtitle = ellipsizeSubtitle(maxTextWidth)
            canvas.drawText(subtitle, 0, subtitle.length, textX, cy + dp(11.5f), subtitlePaint)
        }

        // 3. 跳动音轨波形：6 根圆头竖条，各自不同频率与相位，自下而上生长
        if (barsAlpha > 0.01f) {
            canvas.save()
            canvas.translate(barsX, 0f)
            barsPaint.alpha = (barsAlpha * 255f).toInt()
            val barW = dp(3f)
            val gap = dp(3.5f)
            val minH = dp(4f)
            val maxH = dp(20f)
            val bottom = cy + dp(10f)
            val seconds = now / 1000f
            for (i in 0 until 6) {
                val x = i * (barW + gap)
                val speed = 3.6f + i * 0.55f
                val energy = 0.5f + 0.5f * sin(seconds * speed + i * 1.25f)
                // 叠一层慢频，让高低起伏更自然；两端略低、中间略高
                val shape = 0.72f + 0.28f * sin(i * 0.95f + 0.9f)
                val barH = minH + (maxH - minH) * energy * shape
                canvas.drawRoundRect(x, bottom - barH, x + barW, bottom, barW / 2f, barW / 2f, barsPaint)
            }
            canvas.restore()
        }
    }

    private fun ellipsizeTitle(maxWidth: Float): CharSequence {
        val key = titleText to maxWidth.toInt()
        val cached = titleLayout
        if (cached != null && titleLayoutKey == key) return cached
        val result = TextUtils.ellipsize(titleText, titlePaint, maxWidth, TextUtils.TruncateAt.END)
        titleLayout = result
        titleLayoutKey = key
        return result
    }

    private fun ellipsizeSubtitle(maxWidth: Float): CharSequence {
        val key = subtitleText to maxWidth.toInt()
        val cached = subtitleLayout
        if (cached != null && subtitleLayoutKey == key) return cached
        val result = TextUtils.ellipsize(subtitleText, subtitlePaint, maxWidth, TextUtils.TruncateAt.END)
        subtitleLayout = result
        subtitleLayoutKey = key
        return result
    }

    // ------------------------------------------------------------------ 抖音风格音符

    /**
     * 在 (cx, cy) 为中心、边长 size 的方框内构建 24 单位视口的八分音符：
     * 旋转 -22° 的椭圆符头 + 圆角符干 + 向右飘出的弧形符尾。
     * 同一路径分别以 青(#25F4EE) / 粉(#FE2C55) 左右错位叠底，再盖白色主体，形成抖音品牌配色。
     */
    private fun buildNotePath(target: Path, cx: Float, cy: Float, size: Float) {
        target.reset()
        val k = size / 24f
        val ox = cx - 12f * k
        val oy = cy - 12.2f * k

        // 符头
        tempRect.set(ox + 3.9f * k, oy + 13.6f * k, ox + 12.3f * k, oy + 21.2f * k)
        tempPath.reset()
        tempPath.addOval(tempRect, Path.Direction.CW)
        tempMatrix.reset()
        tempMatrix.setRotate(-22f, ox + 8.1f * k, oy + 17.4f * k)
        tempPath.transform(tempMatrix)
        target.addPath(tempPath)

        // 符干
        target.addRoundRect(
            ox + 10.6f * k, oy + 4.0f * k, ox + 12.7f * k, oy + 17.6f * k,
            1.05f * k, 1.05f * k, Path.Direction.CW
        )

        // 符尾
        tempPath.reset()
        tempPath.moveTo(ox + 12.7f * k, oy + 4.0f * k)
        tempPath.cubicTo(ox + 16.6f * k, oy + 4.6f * k, ox + 19.9f * k, oy + 6.2f * k, ox + 19.9f * k, oy + 10.8f * k)
        tempPath.cubicTo(ox + 18.9f * k, oy + 8.6f * k, ox + 16.2f * k, oy + 8.4f * k, ox + 12.7f * k, oy + 8.8f * k)
        tempPath.close()
        target.addPath(tempPath)
    }

    private fun drawNote(canvas: Canvas, cx: Float, cy: Float, size: Float, alpha: Float, glow: Boolean) {
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0.01f) return
        if (glow) {
            canvas.save()
            canvas.translate(cx, cy)
            glowPaint.alpha = (150f * a).toInt().coerceIn(0, 255)
            canvas.drawCircle(0f, 0f, dp(11f), glowPaint)
            canvas.restore()
        }
        val offset = size * 0.055f

        buildNotePath(notePath, cx - offset, cy, size)
        noteCyan.alpha = (235f * a).toInt().coerceIn(0, 255)
        canvas.drawPath(notePath, noteCyan)

        buildNotePath(notePath, cx + offset, cy, size)
        notePink.alpha = (235f * a).toInt().coerceIn(0, 255)
        canvas.drawPath(notePath, notePink)

        buildNotePath(notePath, cx, cy, size)
        noteWhite.alpha = (255f * a).toInt().coerceIn(0, 255)
        canvas.drawPath(notePath, noteWhite)
    }

    // ------------------------------------------------------------------ 手势

    private val touchSlop: Float = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressTimeout: Long = 440L

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downTime = 0L
    private var dragging = false
    private var longPressFired = false

    private val longPressRunnable = Runnable {
        if (!dragging && !longPressFired) {
            longPressFired = true
            runCatching { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
            animatePress(0f)
            callbacks?.onLongPressReset()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                lastX = downX
                lastY = downY
                downTime = SystemClock.uptimeMillis()
                dragging = false
                longPressFired = false
                animatePress(1f)
                removeCallbacks(longPressRunnable)
                postDelayed(longPressRunnable, longPressTimeout)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - lastX
                val dy = event.rawY - lastY
                lastX = event.rawX
                lastY = event.rawY
                if (!dragging) {
                    val totalX = event.rawX - downX
                    val totalY = event.rawY - downY
                    if (hypot(totalX, totalY) > touchSlop * 1.35f) {
                        removeCallbacks(longPressRunnable)
                        dragging = true
                        longPressFired = false
                        animatePress(0f)
                        runCatching { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                        callbacks?.onDragStart()
                    }
                }
                if (dragging) callbacks?.onDragBy(dx, dy)
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                animatePress(0f)
                if (dragging) {
                    dragging = false
                    callbacks?.onDragEnd()
                } else if (!longPressFired) {
                    val duration = SystemClock.uptimeMillis() - downTime
                    val totalX = event.rawX - downX
                    val totalY = event.rawY - downY
                    val isFastSwipeUp = duration < 340L && totalY < -dp(16f) && abs(totalY) > abs(totalX) * 1.2f
                    if (isFastSwipeUp) {
                        callbacks?.onSwipeUp()
                    } else {
                        performClick()
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                dragging = false
                animatePress(0f)
                return true
            }

            // 窗口带 FLAG_WATCH_OUTSIDE_TOUCH 时，点击窗口外会收到 ACTION_OUTSIDE
            MotionEvent.ACTION_OUTSIDE -> {
                callbacks?.onOutsideTouch()
                return false
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        callbacks?.onTap()
        return true
    }

    private fun animatePress(target: Float) {
        pressAnimator?.cancel()
        val from = press
        if (from == target) return
        pressAnimator = ValueAnimator.ofFloat(from, target).apply {
            duration = if (target > from) 150L else 340L
            interpolator = if (target > from) JellyInterpolator(damping = 0.7f, omega = 22f) else JellyInterpolator(damping = 0.55f, omega = 18f)
            addUpdateListener { animator ->
                press = animator.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    companion object {
        private const val SIM_LABEL = "SIM1 5G"
        private const val BREATH_PERIOD_MS = 1600L
        private const val TWO_PI = (Math.PI * 2).toFloat()
        private const val PRESS_SCALE = 0.055f

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
    }
}
