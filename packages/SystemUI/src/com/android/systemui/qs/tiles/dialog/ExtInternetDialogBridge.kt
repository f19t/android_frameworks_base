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

package com.android.systemui.qs.tiles.dialog

import android.content.Intent
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.provider.Settings
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyDisplayInfo
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.internal.jank.InteractionJankMonitor
import com.android.settingslib.wifi.WifiUtils
import com.android.systemui.animation.DialogCuj
import com.android.systemui.animation.DialogTransitionAnimator
import com.android.systemui.animation.Expandable
import com.android.systemui.coroutines.newTracingContext
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.ext.controlcenter.ui.ControlCenterInternetSheet
import com.android.systemui.ext.controlcenter.ui.WlanDialogState
import com.android.systemui.ext.controlcenter.ui.createControlCenterDialog
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.shade.domain.interactor.ShadeDialogContextInteractor
import com.android.systemui.statusbar.phone.SystemUIDialog
import com.android.systemui.statusbar.phone.SystemUIDialogFactory
import com.android.wifitrackerlib.WifiEntry
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * 位于 qs.tiles.dialog 包内的桥接类，直接复用系统包内可见的 [InternetDetailsContentController]，
 * 无需修改控制器源码即可为控制中心提供纯 WLAN 底部弹窗。
 */
@SysUISingleton
class ExtInternetDialogBridge
@Inject
constructor(
    private val controllerProvider: Provider<InternetDetailsContentController>,
    private val systemUIDialogFactory: SystemUIDialogFactory,
    private val dialogTransitionAnimator: DialogTransitionAnimator,
    private val shadeDialogContextInteractor: ShadeDialogContextInteractor,
    private val activityStarter: ActivityStarter,
    @Background private val bgDispatcher: CoroutineDispatcher,
    @Main private val mainHandler: Handler,
) {
    private var currentDialog: SystemUIDialog? = null

    fun show(canConfigWifi: Boolean, aboveStatusBar: Boolean, expandable: Expandable?): Boolean {
        if (currentDialog != null) return true
        val controller = controllerProvider.get()
        val scope = CoroutineScope(bgDispatcher + newTracingContext("ExtWlanDialogScope"))
        val state =
            MutableStateFlow(
                WlanDialogState(
                    wifiEnabled = controller.isWifiEnabled,
                    canConfigWifi = canConfigWifi,
                    isDeviceLocked = controller.isDeviceLocked,
                )
            )
        val callback =
            object : InternetDetailsContentController.InternetDialogCallback {
                override fun onRefreshCarrierInfo() {}

                override fun onSimStateChanged() {}

                override fun onCapabilitiesChanged(n: Network, nc: NetworkCapabilities) {}

                override fun onLost(network: Network) {}

                override fun onSubscriptionsChanged(defaultDataSubId: Int) {}

                override fun onServiceStateChanged(serviceState: ServiceState) {}

                override fun onDataConnectionStateChanged(s: Int, t: Int) {}

                override fun onSignalStrengthsChanged(ss: SignalStrength) {}

                override fun onUserMobileDataStateChanged(enabled: Boolean) {}

                override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {}

                override fun onCarrierNetworkChange(active: Boolean) {}

                override fun dismissDialog() {
                    mainHandler.post { currentDialog?.dismiss() }
                }

                override fun onAccessPointsChanged(
                    wifiEntries: List<WifiEntry>?,
                    connectedEntry: WifiEntry?,
                    hasMoreWifiEntries: Boolean,
                ) {
                    state.update {
                        it.copy(
                            wifiEnabled = controller.isWifiEnabled,
                            isDeviceLocked = controller.isDeviceLocked,
                            connectedEntry = connectedEntry,
                            wifiEntries = wifiEntries.orEmpty(),
                        )
                    }
                }

                override fun onWifiScan(isScan: Boolean) {
                    state.update {
                        it.copy(
                            wifiEnabled = controller.isWifiEnabled,
                            isScanning = isScan,
                        )
                    }
                }

                override fun onSatelliteModemStateChanged(state: Int) {}
            }

        val dialog =
            systemUIDialogFactory.createControlCenterDialog { d ->
                val uiState by state.collectAsStateWithLifecycle()
                DisposableEffect(d) {
                    controller.onStart(callback, canConfigWifi, scope)
                    onDispose {
                        controller.onStop()
                        scope.cancel()
                        if (currentDialog === d) currentDialog = null
                    }
                }
                ControlCenterInternetSheet(
                    state = uiState,
                    onToggleWifi = { enabled ->
                        controller.setWifiEnabled(enabled)
                        state.update { it.copy(wifiEnabled = enabled) }
                    },
                    onEntryClick = { entry ->
                        when {
                            entry.connectedState != WifiEntry.CONNECTED_STATE_DISCONNECTED -> {
                                openWifiDetails(entry.key, d)
                            }
                            entry.shouldEditBeforeConnect() -> {
                                d.dismiss()
                                val intent =
                                    WifiUtils.getWifiDialogIntent(
                                        entry.key,
                                        /* connectForCaller= */ true,
                                    )
                                activityStarter.postStartActivityDismissingKeyguard(
                                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    0,
                                )
                            }
                            entry.canConnect() -> controller.connect(entry)
                            entry.isSaved -> openWifiDetails(entry.key, d)
                        }
                    },
                    onEntrySettingsClick = { entry -> openWifiDetails(entry.key, d) },
                    onMoreSettings = {
                        d.dismiss()
                        activityStarter.postStartActivityDismissingKeyguard(
                            Intent(Settings.ACTION_WIFI_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            0,
                        )
                    },
                    onDismiss = { d.dismiss() },
                )
            }
        if (!aboveStatusBar) {
            dialog.window?.setType(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        }
        currentDialog = dialog
        dialog.setOnDismissListener { if (currentDialog === dialog) currentDialog = null }

        val transitionController =
            expandable?.dialogTransitionController(
                DialogCuj(InteractionJankMonitor.CUJ_SHADE_DIALOG_OPEN, "ext_wlan")
            )
        if (transitionController != null) {
            dialogTransitionAnimator.show(dialog, transitionController)
        } else {
            dialog.show()
        }
        return true
    }

    private fun openWifiDetails(key: String, dialog: SystemUIDialog) {
        val intent = WifiUtils.getWifiDetailsSettingsIntent(key) ?: return
        dialog.dismiss()
        activityStarter.postStartActivityDismissingKeyguard(
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            0,
        )
    }
}
