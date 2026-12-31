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

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.statusbar.pipeline.mobile.domain.interactor.MobileIconsInteractor
import com.android.systemui.statusbar.policy.domain.interactor.HotspotStatusInteractor
import com.android.systemui.statusbar.policy.vpn.domain.interactor.VpnInteractor
import com.android.systemui.utils.coroutines.flow.conflatedCallbackFlow
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

/** Wi-Fi 和信号之外，胶囊还要用到的网络状态。 */
data class DuoNetworkExtras(
    val hotspotEnabled: Boolean,
    val vpnEnabled: Boolean,
    val vpnValidated: Boolean,
    val deviceEmergencyOnly: Boolean,
    val wifiMetered: Boolean,
)

@SysUISingleton
class DuoNetworkSource
@Inject
constructor(
    hotspotStatusInteractor: HotspotStatusInteractor,
    vpnInteractor: VpnInteractor,
    mobileIconsInteractor: MobileIconsInteractor,
    private val connectivityManager: ConnectivityManager,
    @Background private val bgDispatcher: CoroutineDispatcher,
) {
    /**
     * 连着的 Wi-Fi 是否按流量计费。
     *
     * 系统的 hotspotDeviceType 只认同一账号共享的即时热点，手动连上的普通手机热点一律是 NONE。
     * 手机热点会主动声明自己按流量计费，用它来补上。用户手动设为“按流量计费”的 Wi-Fi 也会被算进来。
     */
    private val wifiMetered: Flow<Boolean> =
        conflatedCallbackFlow {
                val metered = mutableMapOf<Network, Boolean>()
                val callback =
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onCapabilitiesChanged(
                            network: Network,
                            networkCapabilities: NetworkCapabilities,
                        ) {
                            metered[network] =
                                !networkCapabilities.hasCapability(
                                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED
                                )
                            trySend(metered.containsValue(true))
                        }

                        override fun onLost(network: Network) {
                            metered.remove(network)
                            trySend(metered.containsValue(true))
                        }
                    }
                trySend(false)
                connectivityManager.registerNetworkCallback(
                    NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .build(),
                    callback,
                )
                awaitClose { connectivityManager.unregisterNetworkCallback(callback) }
            }
            .distinctUntilChanged()
            .flowOn(bgDispatcher)

    val extras: Flow<DuoNetworkExtras> =
        combine(
                hotspotStatusInteractor.isEnabled,
                vpnInteractor.vpnState,
                mobileIconsInteractor.isDeviceInEmergencyCallsOnlyMode,
                wifiMetered,
            ) { hotspot, vpn, emergencyOnly, metered ->
                DuoNetworkExtras(
                    hotspotEnabled = hotspot,
                    vpnEnabled = vpn.isEnabled,
                    vpnValidated = vpn.isValidated,
                    deviceEmergencyOnly = emergencyOnly,
                    wifiMetered = metered,
                )
            }
            .distinctUntilChanged()
}
