package com.island.live

import android.app.Application
import android.util.Log
import com.island.live.core.ServiceLocator

/** 进程入口：预热仓库单例，保证 Service 与 Activity 拿到的是同一份状态。 */
class IslandApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ServiceLocator.repository(this)
        Log.i("IslandApp", "process started, ws=${ServiceLocator.prefs(this).wsUrl}")
    }
}
