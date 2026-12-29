/*
 * Copyright (C) 2026 f19t
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.ext.sidebar

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SidebarSettings(
    val side: String = SIDE_RIGHT,
    val position: String = POS_UPPER,
    val apps: List<String> = emptyList(),
) {
    val isRight: Boolean
        get() = side != SIDE_LEFT

    /** 感应条竖向中心百分比（偏上 26%、中上 38%、居中 50%，避开底部高频侧滑返回）。 */
    val verticalFraction: Float
        get() =
            when (position) {
                POS_TOP -> 0.26f
                POS_MIDDLE -> 0.50f
                else -> 0.38f
            }

    companion object {
        const val SIDE_RIGHT = "right"
        const val SIDE_LEFT = "left"
        const val POS_TOP = "top"
        const val POS_UPPER = "upper"
        const val POS_MIDDLE = "middle"
        const val MAX_APPS = 10
    }
}

/**
 * 侧边栏私有配置存储（仅存在 SystemUI 私有 SharedPreferences，不写入 Settings.Secure）。
 */
class SidebarConfig(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(readFromPrefs())
    val settings: StateFlow<SidebarSettings> = _settings.asStateFlow()

    fun applyBroadcast(intent: Intent) {
        val side =
            intent.getStringExtra(EXTRA_SIDE)?.takeIf {
                it == SidebarSettings.SIDE_LEFT || it == SidebarSettings.SIDE_RIGHT
            } ?: SidebarSettings.SIDE_RIGHT
        val position =
            intent.getStringExtra(EXTRA_POSITION)?.takeIf {
                it == SidebarSettings.POS_TOP ||
                    it == SidebarSettings.POS_UPPER ||
                    it == SidebarSettings.POS_MIDDLE
            } ?: SidebarSettings.POS_UPPER
        val apps =
            intent.getStringArrayListExtra(EXTRA_APPS)
                .orEmpty()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(SidebarSettings.MAX_APPS)
        prefs
            .edit()
            .putString(KEY_SIDE, side)
            .putString(KEY_POSITION, position)
            .putString(KEY_APPS, apps.joinToString(","))
            .apply()
        _settings.value = SidebarSettings(side = side, position = position, apps = apps)
    }

    private fun readFromPrefs(): SidebarSettings {
        val side =
            prefs.getString(KEY_SIDE, SidebarSettings.SIDE_RIGHT)?.takeIf {
                it == SidebarSettings.SIDE_LEFT || it == SidebarSettings.SIDE_RIGHT
            } ?: SidebarSettings.SIDE_RIGHT
        val position =
            prefs.getString(KEY_POSITION, SidebarSettings.POS_UPPER)?.takeIf {
                it == SidebarSettings.POS_TOP ||
                    it == SidebarSettings.POS_UPPER ||
                    it == SidebarSettings.POS_MIDDLE
            } ?: SidebarSettings.POS_UPPER
        val apps =
            prefs
                .getString(KEY_APPS, "")
                .orEmpty()
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(SidebarSettings.MAX_APPS)
        return SidebarSettings(side = side, position = position, apps = apps)
    }

    companion object {
        const val ACTION_UPDATE_SIDEBAR_CONFIG =
            "com.android.systemui.ext.ACTION_UPDATE_SIDEBAR_CONFIG"
        const val EXTRA_SIDE = "side"
        const val EXTRA_POSITION = "position"
        const val EXTRA_APPS = "apps"

        private const val PREFS_NAME = "ext_sidebar_config"
        private const val KEY_SIDE = "side"
        private const val KEY_POSITION = "position"
        private const val KEY_APPS = "apps"
    }
}
