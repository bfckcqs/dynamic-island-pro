package com.island.live.overlay

import android.view.animation.Interpolator
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 欠阻尼弹簧阶跃响应（果冻弹性），归一化为 Interpolator。
 *
 * 连续系统：f(t) = 1 − e^(−ζωt) · [cos(ωd·t) + ζ/√(1−ζ²) · sin(ωd·t)]，其中 ωd = ω√(1−ζ²)
 * 默认 ζ = 0.68、ω = 14：约 5% 的过冲，随后迅速阻尼收敛，手感接近 iOS 灵动岛 / CSS
 * cubic-bezier(0.25, 1, 0.5, 1) 的「果冻」回弹但更有物理惯性。
 *
 * 注意：getInterpolation 在 t=1 处被归一化为精确 1，确保动画结束值严格等于目标值
 * （否则宽度会永远差 0.1dp 停在非整数位置）。
 */
class JellyInterpolator(
    private val damping: Float = 0.68f,
    private val omega: Float = 14f,
) : Interpolator {

    private val omegaD: Float = omega * sqrt(1f - damping * damping)
    private val coefficient: Float = damping / sqrt(1f - damping * damping)
    private val settleValue: Float = raw(1f)

    override fun getInterpolation(input: Float): Float {
        if (input <= 0f) return 0f
        if (input >= 1f) return 1f
        return raw(input) / settleValue
    }

    private fun raw(t: Float): Float {
        val decay = exp((-damping * omega * t).toDouble())
        val angle = omegaD * t
        return (1.0 - decay * (cos(angle.toDouble()) + coefficient * sin(angle.toDouble()))).toFloat()
    }
}
