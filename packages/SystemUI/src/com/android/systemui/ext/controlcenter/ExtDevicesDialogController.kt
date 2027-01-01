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

package com.android.systemui.ext.controlcenter

import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.settingslib.media.MediaDevice
import com.android.systemui.bluetooth.qsdialog.DeviceFetchTrigger
import com.android.systemui.bluetooth.qsdialog.DeviceItem
import com.android.systemui.bluetooth.qsdialog.DeviceItemActionInteractor
import com.android.systemui.bluetooth.qsdialog.DeviceItemInteractor
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.ext.controlcenter.ui.ControlCenterDevicesSheet
import com.android.systemui.ext.controlcenter.ui.createControlCenterDialog
import com.android.systemui.ext.pods.PodsClient
import com.android.systemui.media.dialog.MediaItem
import com.android.systemui.media.dialog.MediaSwitchingController
import com.android.systemui.media.dialog.MediaSwitchingType
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.settings.UserTracker
import com.android.systemui.shade.domain.interactor.ShadeDialogContextInteractor
import com.android.systemui.statusbar.phone.SystemUIDialog
import com.android.systemui.statusbar.phone.SystemUIDialogFactory
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 「我的设备」融合弹窗控制器：复用 [MediaSwitchingController] 与 [DeviceItemInteractor]。 */
@SysUISingleton
class ExtDevicesDialogController
@Inject
constructor(
    private val mediaSwitchingControllerFactory: MediaSwitchingController.Factory,
    private val deviceItemInteractor: DeviceItemInteractor,
    private val deviceItemActionInteractor: DeviceItemActionInteractor,
    private val userTracker: UserTracker,
    private val systemUIDialogFactory: SystemUIDialogFactory,
    private val shadeDialogContextInteractor: ShadeDialogContextInteractor,
    private val activityStarter: ActivityStarter,
    private val podsClient: PodsClient,
    @Main private val mainDispatcher: CoroutineDispatcher,
) {
    private var currentDialog: SystemUIDialog? = null

    private data class OutputState(
        val devices: List<MediaDevice> = emptyList(),
        val activeId: String? = null,
    )

    fun show(mediaPackageName: String?, connectedCount: Int) {
        currentDialog?.dismiss()
        val dialogContext = shadeDialogContextInteractor.context
        val switchingController =
            mediaSwitchingControllerFactory.create(
                mediaPackageName,
                userTracker.userHandle,
                /* mToken= */ null,
                MediaSwitchingType.OUTPUT,
            )
        val outputState = MutableStateFlow(OutputState())

        fun refreshOutputs() {
            val devices =
                switchingController
                    .getMediaItemList()
                    .filterIsInstance<MediaItem.DeviceMediaItem>()
                    .map { it.mediaDevice }
            val activeId = switchingController.getCurrentConnectedMediaDevice()?.id
            outputState.update { it.copy(devices = devices, activeId = activeId) }
        }

        val callback =
            object : MediaSwitchingController.Callback {
                override fun onMediaChanged() = refreshOutputs()

                override fun onMediaStoppedOrPaused() = refreshOutputs()

                override fun onRouteChanged() = refreshOutputs()

                override fun onDeviceListChanged() = refreshOutputs()

                override fun dismissDialog() {
                    currentDialog?.dismiss()
                }

                override fun onQuickAccessButtonsChanged() {}
            }

        val dialog =
            systemUIDialogFactory.createControlCenterDialog { d ->
                val scope = rememberCoroutineScope()
                val outputs by outputState.collectAsStateWithLifecycle()
                val pods by podsClient.pods.collectAsStateWithLifecycle()
                var btDevices by remember { mutableStateOf<List<DeviceItem>>(emptyList()) }

                DisposableEffect(d) {
                    switchingController.start(callback)
                    refreshOutputs()
                    onDispose {
                        switchingController.stop()
                        if (currentDialog === d) currentDialog = null
                    }
                }

                LaunchedEffect(d) {
                    deviceItemInteractor.deviceItemUpdate
                        .onEach { btDevices = it }
                        .launchIn(this)
                    deviceItemInteractor.updateDeviceItems(
                        dialogContext,
                        DeviceFetchTrigger.FIRST_LOAD,
                    )
                    deviceItemInteractor.deviceItemUpdateRequest
                        .onEach {
                            deviceItemInteractor.updateDeviceItems(
                                dialogContext,
                                DeviceFetchTrigger.BLUETOOTH_CALLBACK_RECEIVED,
                            )
                        }
                        .launchIn(this)
                }

                val outputNames =
                    remember(outputs.devices) { outputs.devices.map { it.name }.toSet() }
                val otherDevices =
                    remember(btDevices, outputNames) {
                        btDevices.filterNot { it.deviceName in outputNames }
                    }

                ControlCenterDevicesSheet(
                    connectedCount = connectedCount,
                    audioOutputs = outputs.devices,
                    activeOutputId = outputs.activeId,
                    otherDevices = otherDevices,
                    pods = pods,
                    onSelectOutput = { device ->
                        switchingController.connectDevice(device)
                        outputState.update { it.copy(activeId = device.id) }
                    },
                    onOtherDeviceClick = { item ->
                        scope.launch(mainDispatcher) {
                            deviceItemActionInteractor.onClick(item, d)
                        }
                    },
                    onBluetoothSettings = {
                        d.dismiss()
                        activityStarter.postStartActivityDismissingKeyguard(
                            Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            0,
                        )
                    },
                    onDismiss = { d.dismiss() },
                )
            }
        currentDialog = dialog
        dialog.setOnDismissListener { if (currentDialog === dialog) currentDialog = null }
        dialog.show()
    }
}
