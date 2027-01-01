package com.island.live.core

import android.content.Context
import com.island.live.data.IslandRepositoryImpl
import com.island.live.data.IslandWebSocketManager
import com.island.live.domain.IslandRepository

/**
 * 极简依赖容器：进程内唯一 Prefs / Repository。
 * Application、Activity、Service 都从这里取同一份实例，避免「Activity 一份状态、Service 另一份状态」的割裂。
 */
object ServiceLocator {

    @Volatile
    private var prefsRef: Prefs? = null

    @Volatile
    private var repositoryRef: IslandRepository? = null

    fun prefs(context: Context): Prefs =
        prefsRef ?: synchronized(this) { prefsRef ?: Prefs(context).also { prefsRef = it } }

    fun repository(context: Context): IslandRepository =
        repositoryRef ?: synchronized(this) {
            repositoryRef ?: IslandRepositoryImpl(IslandWebSocketManager()).also { repositoryRef = it }
        }
}
