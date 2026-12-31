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
    /** 网络类型文字，例如 5G；系统没有对应的网络类型时为 null。 */
    val networkType: String?,
    val inService: Boolean,
    val emergencyOnly: Boolean,
    val dataEnabled: Boolean,
)

/** 网络位置的主图形。 */
enum class DuoNetworkIcon {
    /** 没有任何网络可画，圆环里改显示电量。 */
    NONE,
    WIFI,
    /** 连着别人的热点。 */
    HOTSPOT_CLIENT,
    /** 自己开着热点。 */
    HOTSPOT,
    AIRPLANE,
    /** 网络类型文字，例如 5G。 */
    LABEL,
    /** 有信号，但没有可写的网络类型，例如关了移动数据。 */
    BARS,
    NO_SERVICE,
    SOS,
    /** 只有 VPN，没有别的网络图形可以附着，例如无卡时用有线网络。 */
    VPN,
}

/** 附在主图形旁边的小标记，最多一个。 */
enum class DuoNetworkBadge {
    NONE,
    NO_INTERNET,
    VPN,
    /** VPN 已连上，但还不能上网。 */
    VPN_UNVALIDATED,
    AIRPLANE,
}

data class DuoNetworkMark(
    val icon: DuoNetworkIcon,
    val label: String = "",
    val badge: DuoNetworkBadge = DuoNetworkBadge.NONE,
) {
    /** 钥匙是横长的，放在主图形下方，占用的高度比其他小标记多。 */
    val isStacked: Boolean
        get() = badge == DuoNetworkBadge.VPN || badge == DuoNetworkBadge.VPN_UNVALIDATED
}

/** Duo 极简环 ↔ 光环胶囊 状态栏指示器的共享状态快照。 */
data class DuoStatusBarState(
    val batteryLevel: Int? = null,
    val isCharging: Boolean = false,
    val isPowerSave: Boolean = false,
    val isBatteryDefender: Boolean = false,
    val isCritical: Boolean = false,
    val showPercentSetting: Boolean = false,
    val chargingWatts: Int = 0,
    val wifiConnected: Boolean = false,
    val wifiLevel: Int = 0,
    val wifiNoInternet: Boolean = false,
    val isAirplaneMode: Boolean = false,
    val sims: List<DuoSimSignal> = emptyList(),
    /** 连着的 Wi-Fi 是别人的热点。 */
    val wifiIsHotspot: Boolean = false,
    val hotspotEnabled: Boolean = false,
    val vpnEnabled: Boolean = false,
    val vpnValidated: Boolean = false,
    /** 整机只能打紧急电话。 */
    val deviceEmergencyOnly: Boolean = false,
    val dualIslandActive: Boolean = false,
) {
    /**
     * 开启系统电量百分比，或充电且有有效功率时拉展为光环胶囊；
     * 若顶部同时有两个灵动岛活动挤压空间，则自动临时收束回 24dp 圆环。
     */
    val shouldShowCapsule: Boolean
        get() = (showPercentSetting || showWattageInSlot) && !dualIslandActive

    /** 充电期间胶囊右槽位一直显示实时瓦数（例如 27W），电量看外圈；充满或暂停充电时改回电量。 */
    val showWattageInSlot: Boolean
        get() = isCharging && chargingWatts > 0

    /** 圆环中心和胶囊左侧画什么。 */
    val networkMark: DuoNetworkMark = resolveNetworkMark()

    private fun resolveNetworkMark(): DuoNetworkMark {
        val icon =
            when {
                hotspotEnabled -> DuoNetworkIcon.HOTSPOT
                wifiConnected && wifiIsHotspot -> DuoNetworkIcon.HOTSPOT_CLIENT
                wifiConnected -> DuoNetworkIcon.WIFI
                isAirplaneMode -> DuoNetworkIcon.AIRPLANE
                sims.isNotEmpty() -> resolveMobileIcon()
                vpnEnabled -> DuoNetworkIcon.VPN
                else -> DuoNetworkIcon.NONE
            }
        val onWifi = icon == DuoNetworkIcon.WIFI || icon == DuoNetworkIcon.HOTSPOT_CLIENT
        val badge =
            when {
                icon == DuoNetworkIcon.VPN -> DuoNetworkBadge.NONE
                onWifi && wifiNoInternet -> DuoNetworkBadge.NO_INTERNET
                vpnEnabled && vpnValidated -> DuoNetworkBadge.VPN
                vpnEnabled -> DuoNetworkBadge.VPN_UNVALIDATED
                isAirplaneMode && icon != DuoNetworkIcon.AIRPLANE -> DuoNetworkBadge.AIRPLANE
                else -> DuoNetworkBadge.NONE
            }
        val label =
            if (icon == DuoNetworkIcon.LABEL) sims.firstOrNull()?.networkType.orEmpty() else ""
        return DuoNetworkMark(icon, label, badge)
    }

    /** 主卡排在第一位。两张卡都没有服务才算无服务。 */
    private fun resolveMobileIcon(): DuoNetworkIcon {
        val primary = sims.first()
        return when {
            sims.none { it.inService } ->
                if (deviceEmergencyOnly || sims.any { it.emergencyOnly }) DuoNetworkIcon.SOS
                else DuoNetworkIcon.NO_SERVICE
            !primary.inService || !primary.dataEnabled || primary.networkType == null ->
                DuoNetworkIcon.BARS
            else -> DuoNetworkIcon.LABEL
        }
    }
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
            res.getString(com.android.internal.R.string.status_bar_hotspot),
            res.getString(com.android.internal.R.string.status_bar_vpn),
        )
}
