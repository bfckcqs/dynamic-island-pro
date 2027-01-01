package com.island.live.core

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * SYSTEM_ALERT_WINDOW（显示在其他应用上层）权限工具。
 * 特殊权限不能用 requestPermissions 申请，只能跳系统授权页后回到前台复检。
 */
object OverlayPermission {

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** 构造跳转「显示在其他应用上层」授权页的 Intent（带 package: URI 直达本应用条目） */
    fun overlaySettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))

    /**
     * 兜底跳转：少数 ROM 没有 ACTION_MANAGE_OVERLAY_PERMISSION 页面，
     * 回退到应用详情页，避免 ActivityNotFoundException 直接把设置页崩掉。
     */
    fun openSettings(context: Context) {
        val packageUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
        )
        for (intent in candidates) {
            try {
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                // 尝试下一个候选
            } catch (_: SecurityException) {
                // 个别 ROM 限制，尝试下一个候选
            }
        }
    }

    /** 通知权限（Android 13+ 可选；拒绝后服务仍可运行，仅通知栏不显示） */
    fun needsNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
}
