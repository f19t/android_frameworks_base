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

package com.android.systemui.ext.island

import android.content.Context
import android.os.BatteryManager
import android.text.format.Formatter
import com.android.settingslib.bluetooth.CachedBluetoothDevice
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.ext.pods.PodsClient
import com.android.systemui.res.R
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.BatteryController.BatteryStateChangeCallback
import com.android.systemui.statusbar.policy.BluetoothController
import com.android.systemui.statusbar.policy.FlashlightController
import com.android.systemui.util.time.SystemClock
import java.text.NumberFormat
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeoutOrNull

/** 充电、耳机和手电筒。充电和耳机只在刚接上时提示几秒。 */
@SysUISingleton
@OptIn(ExperimentalCoroutinesApi::class)
class IslandDeviceSource
@Inject
constructor(
    @Application private val context: Context,
    @Main private val mainDispatcher: CoroutineDispatcher,
    @Background private val backgroundDispatcher: CoroutineDispatcher,
    private val batteryController: BatteryController,
    private val bluetoothController: BluetoothController,
    private val flashlightController: FlashlightController,
    private val podsClient: PodsClient,
    private val systemClock: SystemClock,
) {
    private val batteryManager by lazy { context.getSystemService(BatteryManager::class.java)!! }

    val charging: Flow<List<IslandItem>> =
        callbackFlow {
                var plugged = batteryController.isPluggedIn
                val callback =
                    object : BatteryStateChangeCallback {
                        override fun onBatteryLevelChanged(
                            level: Int,
                            pluggedIn: Boolean,
                            charging: Boolean,
                        ) {
                            if (pluggedIn && !plugged) trySend(level)
                            // 刚提示就拔掉，马上收起
                            if (!pluggedIn && plugged) trySend(null)
                            plugged = pluggedIn
                        }
                    }
                batteryController.addCallback(callback)
                awaitClose { batteryController.removeCallback(callback) }
            }
            .flowOn(mainDispatcher)
            .transformLatest { level ->
                if (level != null) {
                    emit(listOf(chargingItem(level)))
                    delay(TRANSIENT_MS)
                }
                emit(emptyList())
            }
            .onStart { emit(emptyList()) }
            .flowOn(backgroundDispatcher)

    val headset: Flow<List<IslandItem>> =
        callbackFlow {
                fun connected() =
                    bluetoothController.connectedDevices.filter { it.isAudio() }
                        .associateBy { it.address }

                // 系统界面刚启动时，已连接的设备要过一会儿才查到，不能当成新连接
                val readyAt = systemClock.elapsedRealtime() + CONNECTION_FETCH_MS
                var known: Set<String> = connected().keys
                val callback =
                    object : BluetoothController.Callback {
                        override fun onBluetoothStateChange(enabled: Boolean) = check()

                        override fun onBluetoothDevicesChanged() = check()

                        private fun check() {
                            val now = connected()
                            if (systemClock.elapsedRealtime() >= readyAt) {
                                now.entries
                                    .firstOrNull { it.key !in known }
                                    ?.let { trySend(it.value) }
                            }
                            known = now.keys
                        }
                    }
                bluetoothController.addCallback(callback)
                awaitClose { bluetoothController.removeCallback(callback) }
            }
            .flowOn(mainDispatcher)
            .transformLatest { device ->
                // 电量比连接晚一点才报上来
                delay(BATTERY_REPORT_MS)
                // AirPods 由 IslandPodsSource 提示。一直读不到它的电量时才按普通耳机提示
                if (podsClient.pods.value?.address == device.address) {
                    val reported =
                        withTimeoutOrNull(PODS_REPORT_MS) {
                            podsClient.pods.first { it == null || it.lowestLevel != null }
                            true
                        }
                    if (reported == true) return@transformLatest
                }
                emit(listOf(headsetItem(device)))
                delay(TRANSIENT_MS)
                emit(emptyList())
            }
            .onStart { emit(emptyList()) }
            .flowOn(backgroundDispatcher)

    val torch: Flow<List<IslandItem>> =
        callbackFlow {
                val listener =
                    object : FlashlightController.FlashlightListener {
                        override fun onFlashlightChanged(enabled: Boolean) {
                            trySend(enabled)
                        }

                        override fun onFlashlightError() {
                            trySend(false)
                        }

                        override fun onFlashlightAvailabilityChanged(available: Boolean) {
                            if (!available) trySend(false)
                        }
                    }
                // 控制器只保存弱引用，awaitClose 里的引用让监听器一直有效
                flashlightController.addCallback(listener)
                awaitClose { flashlightController.removeCallback(listener) }
            }
            .flowOn(mainDispatcher)
            .conflate()
            .onStart { emit(false) }
            .distinctUntilChanged()
            .map { on -> if (on) listOf(torchItem()) else emptyList() }

    private fun chargingItem(level: Int): IslandItem {
        // 刚接上时系统还没有估算结果，返回 -1
        val remaining = batteryManager.computeChargeTimeRemaining()
        return IslandItem(
            key = "charging",
            kind = IslandKind.Charging,
            icon = IslandIcon.Symbol(R.drawable.ic_ext_bolt),
            trailing = IslandText.Plain(percent(level)),
            title =
                context.getString(
                    if (level >= 100) R.string.ext_island_charged else R.string.ext_island_charging
                ),
            subtitle =
                if (remaining > 0 && level < 100) {
                    context.getString(
                        R.string.ext_island_charging_full_in,
                        Formatter.formatShortElapsedTimeRoundingUpToMinutes(context, remaining),
                    )
                } else {
                    null
                },
        )
    }

    private fun headsetItem(device: CachedBluetoothDevice): IslandItem {
        val level = device.minBatteryLevelWithMemberDevices
        return IslandItem(
            key = "headset:${device.address}",
            kind = IslandKind.Headset,
            icon = IslandIcon.Symbol(R.drawable.ic_ext_headset),
            trailing = if (level in 0..100) IslandText.Plain(percent(level)) else null,
            title = context.getString(R.string.ext_island_headset),
            subtitle = device.name,
        )
    }

    private fun torchItem() =
        IslandItem(
            key = "torch",
            kind = IslandKind.Torch,
            icon = IslandIcon.Symbol(R.drawable.ic_ext_torch),
            trailing = IslandText.Plain(context.getString(R.string.ext_island_torch_short)),
            title = context.getString(R.string.ext_island_torch),
            emphasis = null,
            actions =
                listOf(
                    IslandAction(context.getString(R.string.ext_island_turn_off)) {
                        flashlightController.setFlashlight(false)
                    }
                ),
        )

    private fun percent(level: Int) =
        NumberFormat.getPercentInstance().format(level / 100f)

    private fun CachedBluetoothDevice.isAudio() = isConnectedA2dpDevice || isConnectedLeAudioDevice

    private companion object {
        const val TRANSIENT_MS = 5_000L
        const val BATTERY_REPORT_MS = 800L
        const val PODS_REPORT_MS = 3_000L
        const val CONNECTION_FETCH_MS = 5_000L
    }
}
