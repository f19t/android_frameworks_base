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

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.statusbar.pipeline.airplane.domain.interactor.AirplaneModeInteractor
import com.android.systemui.statusbar.pipeline.battery.data.repository.BatteryRepository
import com.android.systemui.statusbar.pipeline.battery.domain.interactor.BatteryInteractor
import com.android.systemui.statusbar.pipeline.mobile.domain.interactor.MobileIconInteractor
import com.android.systemui.statusbar.pipeline.mobile.domain.interactor.MobileIconsInteractor
import com.android.systemui.statusbar.pipeline.mobile.domain.model.SignalIconModel
import com.android.systemui.statusbar.pipeline.wifi.domain.interactor.WifiInteractor
import com.android.systemui.statusbar.pipeline.wifi.shared.model.WifiNetworkModel
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 订阅 SystemUI 原生电量、Wi-Fi、蜂窝、热点、VPN 和飞行模式管线，
 * 维护 [DuoStatusBarStore.state]（默认直接启用，无需额外设置开关）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@SysUISingleton
class DuoStatusBarStartable
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    private val batteryInteractor: BatteryInteractor,
    private val wifiInteractor: WifiInteractor,
    private val mobileIconsInteractor: MobileIconsInteractor,
    private val airplaneModeInteractor: AirplaneModeInteractor,
    private val powerInteractor: PowerInteractor,
    private val networkSource: DuoNetworkSource,
    @Background private val bgDispatcher: CoroutineDispatcher,
) : CoreStartable {

    private data class BatterySnap(
        val level: Int?,
        val isCharging: Boolean,
        val isPowerSave: Boolean,
        val isBatteryDefender: Boolean,
        val isCritical: Boolean,
        val showPercentSetting: Boolean,
    )

    private data class WifiSnap(
        val connected: Boolean,
        val level: Int,
        val noInternet: Boolean,
        val isHotspot: Boolean,
    )

    private val batteryManager by lazy {
        context.getSystemService(BatteryManager::class.java)
    }

    private val chargingWatts = MutableStateFlow(0)

    override fun start() {
        val batteryFlow: Flow<BatterySnap> =
            combine(
                combine(
                    batteryInteractor.level,
                    batteryInteractor.isCharging,
                    batteryInteractor.powerSave,
                ) { level, charging, powerSave ->
                    Triple(level, charging, powerSave)
                },
                combine(
                    batteryInteractor.isBatteryDefenderEnabled,
                    batteryInteractor.isCritical,
                    batteryInteractor.showBatteryPercentMode,
                ) { defender, critical, percentMode ->
                    Triple(defender, critical, percentMode)
                },
            ) { first, second ->
                BatterySnap(
                    level = first.first,
                    isCharging = first.second,
                    isPowerSave = first.third,
                    isBatteryDefender = second.first,
                    isCritical = second.second,
                    showPercentSetting = second.third != BatteryRepository.SHOW_PERCENT_HIDDEN,
                )
            }

        // 充电期间持续显示实时功率；熄屏暂停采样，亮屏立即重采，拔线清零
        scope.launch {
            combine(batteryInteractor.isCharging, powerInteractor.isInteractive) {
                    charging,
                    interactive ->
                    charging to interactive
                }
                .distinctUntilChanged()
                .collectLatest { (charging, interactive) ->
                    if (!charging) {
                        chargingWatts.value = 0
                    } else if (interactive) {
                        trackChargingWatts()
                    }
                }
        }

        val wifiFlow: Flow<WifiSnap> =
            wifiInteractor.wifiNetwork
                .map { model ->
                    when (model) {
                        is WifiNetworkModel.Active ->
                            WifiSnap(
                                connected = true,
                                // 与 AOSP WifiIcons.java 保持一致：将 0..4 映射到 3 段圆弧
                                level =
                                    when (model.level) {
                                        0 -> 0
                                        1 -> 1
                                        2, 3 -> 2
                                        else -> 3
                                    },
                                noInternet = model.showExclamation,
                                isHotspot =
                                    model.hotspotDeviceType !=
                                        WifiNetworkModel.HotspotDeviceType.NONE,
                            )
                        is WifiNetworkModel.CarrierMerged ->
                            WifiSnap(
                                connected = true,
                                level = model.level.coerceIn(0, 3),
                                noInternet = false,
                                isHotspot = false,
                            )
                        else ->
                            WifiSnap(
                                connected = false,
                                level = 0,
                                noInternet = false,
                                isHotspot = false,
                            )
                    }
                }
                .distinctUntilChanged()

        val simsFlow: Flow<List<DuoSimSignal>> =
            combine(
                mobileIconsInteractor.icons,
                mobileIconsInteractor.activeMobileDataSubscriptionId,
            ) { icons, activeSubId ->
                icons to activeSubId
            }
                .flatMapLatest { (icons, activeSubId) ->
                    if (icons.isEmpty()) {
                        flowOf(emptyList())
                    } else {
                        val perSimFlows = icons.map { icon -> icon.toDuoSimFlow(activeSubId) }
                        combine(perSimFlows) { array ->
                            array
                                .sortedByDescending { it.isDataActive }
                                .take(MAX_SIMS)
                        }
                    }
                }
                .distinctUntilChanged()

        scope.launch {
            combine(
                combine(batteryFlow, chargingWatts, wifiFlow) { bat, watts, wifi ->
                    Triple(bat, watts, wifi)
                },
                combine(
                    simsFlow,
                    airplaneModeInteractor.isAirplaneMode,
                    DuoStatusBarStore.dualIslandActive,
                ) { sims, airplane, dualIsland ->
                    Triple(sims, airplane, dualIsland)
                },
                networkSource.extras,
            ) { first, second, net ->
                val bat = first.first
                val watts = first.second
                val wifi = first.third
                val sims = second.first
                val airplane = second.second
                val dualIsland = second.third

                DuoStatusBarState(
                    batteryLevel = bat.level,
                    isCharging = bat.isCharging,
                    isPowerSave = bat.isPowerSave,
                    isBatteryDefender = bat.isBatteryDefender,
                    isCritical = bat.isCritical,
                    showPercentSetting = bat.showPercentSetting,
                    chargingWatts = watts,
                    wifiConnected = wifi.connected,
                    wifiLevel = wifi.level,
                    wifiNoInternet = wifi.noInternet,
                    isAirplaneMode = airplane,
                    sims = sims,
                    wifiIsHotspot = wifi.isHotspot || net.wifiMetered,
                    hotspotEnabled = net.hotspotEnabled,
                    vpnEnabled = net.vpnEnabled,
                    vpnValidated = net.vpnValidated,
                    deviceEmergencyOnly = net.deviceEmergencyOnly,
                    dualIslandActive = dualIsland,
                )
            }
                .collect { DuoStatusBarStore.state.value = it }
        }
    }

    /** 充电且亮屏时持续采样。刚插上时采得密，尽快显示；之后放慢并平滑，避免数字乱跳。 */
    private suspend fun trackChargingWatts() {
        var smoothed = 0f
        var samples = 0
        while (true) {
            val watts = withContext(bgDispatcher) { sampleChargingWatts() }
            smoothed =
                when {
                    watts <= 0f -> 0f
                    smoothed <= 0f -> watts
                    else -> smoothed + (watts - smoothed) * WATTAGE_SMOOTHING
                }
            chargingWatts.value = smoothed.roundToInt()
            samples++
            delay(
                if (samples < FAST_SAMPLE_COUNT) FAST_SAMPLE_INTERVAL_MS else SAMPLE_INTERVAL_MS
            )
        }
    }

    /** 实际充进电池的功率（W）。充满、暂停充电或插着电仍在掉电时返回 0。 */
    private fun sampleChargingWatts(): Float {
        val battery =
            try {
                context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            } catch (_: Throwable) {
                null
            } ?: return 0f
        // 系统的 isCharging 只表示插着电；电流只取绝对值，必须先排除放电，否则会把耗电当成充电功率
        val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        if (status != BatteryManager.BATTERY_STATUS_CHARGING) return 0f

        val voltageMv = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val rawCurrent =
            try {
                batteryManager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0L
            } catch (_: Throwable) {
                0L
            }
        if (rawCurrent == 0L || voltageMv <= 0 || rawCurrent == Long.MIN_VALUE) return 0f
        val absCurrent = abs(rawCurrent)
        // 不同厂商内核上报电流单位可能为 µA 或 mA，按量级归一化
        val currentMa = if (absCurrent > CURRENT_UA_THRESHOLD) absCurrent / 1000f else absCurrent.toFloat()
        return ((currentMa * voltageMv) / 1_000_000f).coerceIn(0f, MAX_WATTS)
    }

    private fun MobileIconInteractor.toDuoSimFlow(activeDataSubId: Int?): Flow<DuoSimSignal> =
        combine(
            signalLevelIcon,
            networkTypeIconGroup,
            isInService,
            isEmergencyOnly,
            isDataEnabled,
        ) { signalModel, ratModel, inService, emergencyOnly, dataEnabled ->
            val (rawLevel, numBars) =
                when (signalModel) {
                    is SignalIconModel.CellularTypeIconModel ->
                        signalModel.level to (signalModel.numberOfLevels - 1).coerceIn(4, 5)
                    is SignalIconModel.Satellite -> signalModel.level to 4
                }
            val effectiveLevel = if (inService) rawLevel.coerceIn(0, numBars) else 0
            DuoSimSignal(
                subscriptionId = subscriptionId,
                level = effectiveLevel,
                numberOfLevels = numBars,
                isDataActive = activeDataSubId != null && subscriptionId == activeDataSubId,
                // 系统没有对应图标的类型（例如未知）名称不能直接显示，否则会出现 UNK
                networkType =
                    if (ratModel.iconId == 0) null else formatNetworkLabel(ratModel.name),
                inService = inService,
                emergencyOnly = emergencyOnly,
                dataEnabled = dataEnabled,
            )
        }

    private fun formatNetworkLabel(rawName: String): String? {
        val upper = rawName.trim().uppercase()
        return when {
            upper.isEmpty() -> null
            upper.contains("5G+") || upper.contains("5G_PLUS") -> "5G+"
            upper.contains("5GE") -> "5GE"
            upper.contains("5G") || upper.contains("NR") -> "5G"
            upper.contains("4G+") || upper.contains("4G_PLUS") -> "4G+"
            upper.contains("LTE+") || upper.contains("LTE_PLUS") -> "LTE+"
            upper.contains("LTE") -> "LTE"
            upper.contains("4G") -> "4G"
            upper.contains("H+") || upper.contains("HSPA+") -> "H+"
            upper.contains("H") -> "H"
            upper.contains("3G") -> "3G"
            upper.contains("E") -> "E"
            upper.contains("G") -> "G"
            else -> upper.take(3)
        }
    }

    private companion object {
        const val MAX_SIMS = 2
        const val FAST_SAMPLE_INTERVAL_MS = 750L
        const val FAST_SAMPLE_COUNT = 5
        const val SAMPLE_INTERVAL_MS = 3_000L
        const val WATTAGE_SMOOTHING = 0.4f
        const val CURRENT_UA_THRESHOLD = 20_000L
        const val MAX_WATTS = 240f
    }
}

@Module
interface ExtStatusBarDuoModule {
    @Binds
    @IntoMap
    @ClassKey(DuoStatusBarStartable::class)
    fun bindDuoStatusBarStartable(startable: DuoStatusBarStartable): CoreStartable
}
