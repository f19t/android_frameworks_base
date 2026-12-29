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

package com.android.systemui.ext.statusbar

import android.content.res.Resources
import kotlinx.coroutines.flow.MutableStateFlow

/** 单张 SIM 卡在 Duo 状态栏中的精简信号模型。 */
data class DuoSimSignal(
    val subscriptionId: Int,
    val level: Int,
    val numberOfLevels: Int,
    val isDataActive: Boolean,
    val networkType: String,
    val isRoaming: Boolean,
)

/** Duo 极简环 ↔ 光环胶囊 状态栏指示器的共享状态快照。 */
data class DuoStatusBarState(
    val batteryLevel: Int? = null,
    val isCharging: Boolean = false,
    val isPowerSave: Boolean = false,
    val isBatteryDefender: Boolean = false,
    val isCritical: Boolean = false,
    val showPercentSetting: Boolean = false,
    val chargingWatts: Int = 0,
    val chargingPeekActive: Boolean = false,
    val wifiConnected: Boolean = false,
    val wifiLevel: Int = 0,
    val wifiNoInternet: Boolean = false,
    val isAirplaneMode: Boolean = false,
    val sims: List<DuoSimSignal> = emptyList(),
    val dualIslandActive: Boolean = false,
) {
    /**
     * 开启系统电量百分比或插电 3 秒提示时拉展为光环胶囊；
     * 若顶部同时有两个灵动岛活动挤压空间，则自动临时收束回 24dp 圆环。
     */
    val shouldShowCapsule: Boolean
        get() = (showPercentSetting || chargingPeekActive) && !dualIslandActive

    /** 仅在插电临时拉展且采样到有效功率时，胶囊右槽位展示实时瓦数（例如 27W）。 */
    val showWattageInSlot: Boolean
        get() = chargingPeekActive && isCharging && chargingWatts > 0
}

/** 供主状态栏、锁屏状态栏和灵动岛避让模块共享的轻量状态存储。 */
object DuoStatusBarStore {
    val state = MutableStateFlow(DuoStatusBarState())
    val dualIslandActive = MutableStateFlow(false)

    @JvmStatic
    fun setDualIslandActive(active: Boolean) {
        if (dualIslandActive.value != active) {
            dualIslandActive.value = active
        }
    }

    /** 由 Duo 指示器接管的原生状态栏图标槽位。 */
    @JvmStatic
    fun blockedSlots(res: Resources): Set<String> =
        setOf(
            res.getString(com.android.internal.R.string.status_bar_wifi),
            res.getString(com.android.internal.R.string.status_bar_mobile),
            res.getString(com.android.internal.R.string.status_bar_stacked_mobile),
            res.getString(com.android.internal.R.string.status_bar_airplane),
        )
}
