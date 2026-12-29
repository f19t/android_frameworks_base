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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.internal.jank.InteractionJankMonitor
import com.android.settingslib.volume.domain.interactor.AudioModeInteractor
import com.android.systemui.animation.DialogCuj
import com.android.systemui.animation.DialogTransitionAnimator
import com.android.systemui.animation.Expandable
import com.android.systemui.bluetooth.qsdialog.BluetoothDeviceMetadataInteractor
import com.android.systemui.bluetooth.qsdialog.BluetoothStateInteractor
import com.android.systemui.bluetooth.qsdialog.DeviceFetchTrigger
import com.android.systemui.bluetooth.qsdialog.DeviceItem
import com.android.systemui.bluetooth.qsdialog.DeviceItemActionInteractor
import com.android.systemui.bluetooth.qsdialog.DeviceItemInteractor
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.ext.controlcenter.ui.ControlCenterBluetoothSheet
import com.android.systemui.ext.controlcenter.ui.createControlCenterDialog
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.shade.domain.interactor.ShadeDialogContextInteractor
import com.android.systemui.statusbar.phone.SystemUIDialog
import com.android.systemui.statusbar.phone.SystemUIDialogFactory
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/** 控制中心蓝牙底部弹窗控制器，直接复用系统蓝牙 Interactor，不改动蓝牙 ViewModel 构造函数。 */
@SysUISingleton
class ExtBluetoothDialogController
@Inject
constructor(
    private val deviceItemInteractor: DeviceItemInteractor,
    private val deviceItemActionInteractor: DeviceItemActionInteractor,
    private val bluetoothStateInteractor: BluetoothStateInteractor,
    private val audioModeInteractor: AudioModeInteractor,
    private val bluetoothDeviceMetadataInteractor: BluetoothDeviceMetadataInteractor,
    private val systemUIDialogFactory: SystemUIDialogFactory,
    private val dialogTransitionAnimator: DialogTransitionAnimator,
    private val shadeDialogContextInteractor: ShadeDialogContextInteractor,
    private val activityStarter: ActivityStarter,
    @Main private val mainDispatcher: CoroutineDispatcher,
) {
    private var currentDialog: SystemUIDialog? = null

    fun show(expandable: Expandable?): Boolean {
        currentDialog?.dismiss()
        val dialogContext = shadeDialogContextInteractor.context
        val dialog =
            systemUIDialogFactory.createControlCenterDialog { d ->
                val scope = rememberCoroutineScope()
                val btEnabled by
                    bluetoothStateInteractor.bluetoothStateUpdate.collectAsStateWithLifecycle(false)
                var devices by remember { mutableStateOf<List<DeviceItem>>(emptyList()) }

                LaunchedEffect(d) {
                    deviceItemInteractor.deviceItemUpdate
                        .onEach { devices = it }
                        .launchIn(this)
                    deviceItemInteractor.updateDeviceItems(
                        dialogContext,
                        DeviceFetchTrigger.FIRST_LOAD,
                    )
                    merge(
                            deviceItemInteractor.deviceItemUpdateRequest,
                            audioModeInteractor.isOngoingCall,
                            bluetoothDeviceMetadataInteractor.metadataUpdate,
                        )
                        .onEach {
                            deviceItemInteractor.updateDeviceItems(
                                dialogContext,
                                DeviceFetchTrigger.BLUETOOTH_CALLBACK_RECEIVED,
                            )
                        }
                        .launchIn(this)
                }

                ControlCenterBluetoothSheet(
                    enabled = btEnabled,
                    devices = devices,
                    onToggleBluetooth = { enabled ->
                        scope.launch(mainDispatcher) {
                            bluetoothStateInteractor.setBluetoothEnabled(enabled)
                        }
                    },
                    onDeviceClick = { item ->
                        scope.launch(mainDispatcher) {
                            deviceItemActionInteractor.onClick(item, d)
                        }
                    },
                    onDeviceSettingsClick = { item ->
                        scope.launch(mainDispatcher) {
                            deviceItemActionInteractor.onActionIconClick(item) { intent ->
                                d.dismiss()
                                activityStarter.postStartActivityDismissingKeyguard(
                                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    0,
                                )
                            }
                        }
                    },
                    onPairNewDevice = {
                        d.dismiss()
                        activityStarter.postStartActivityDismissingKeyguard(
                            Intent(ACTION_BLUETOOTH_PAIRING_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            0,
                        )
                    },
                    onMoreSettings = {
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

        val controller =
            expandable?.dialogTransitionController(
                DialogCuj(InteractionJankMonitor.CUJ_SHADE_DIALOG_OPEN, "ext_bluetooth")
            )
        if (controller != null) {
            dialogTransitionAnimator.show(dialog, controller)
        } else {
            dialog.show()
        }
        return true
    }

    private companion object {
        const val ACTION_BLUETOOTH_PAIRING_SETTINGS = "android.settings.BLUETOOTH_PAIRING_SETTINGS"
    }
}
