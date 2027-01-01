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

package com.android.systemui.ext.controlcenter.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.android.settingslib.media.MediaDevice
import com.android.settingslib.media.MediaDevice.MediaDeviceType
import com.android.systemui.bluetooth.qsdialog.DeviceItem
import com.android.systemui.bluetooth.qsdialog.DeviceItemType
import com.android.systemui.ext.pods.Pods
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.res.R

/**
 * 「我的设备」融合底部弹窗：
 * - 上方「音频输出」：实时列出扬声器、耳机、蓝牙与投屏输出，只负责切换，音量在控制中心的滑块里调；
 * - 下方「其他设备」：展示未归入音频输出的蓝牙外设与已保存设备。
 */
@Composable
fun ControlCenterDevicesSheet(
    connectedCount: Int,
    audioOutputs: List<MediaDevice>,
    activeOutputId: String?,
    otherDevices: List<DeviceItem>,
    pods: Pods?,
    onSelectOutput: (MediaDevice) -> Unit,
    onOtherDeviceClick: (DeviceItem) -> Unit,
    onBluetoothSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ExtColors.current

    ControlCenterBottomSheet(
        title = stringResource(R.string.ext_cc_devices),
        onDismiss = onDismiss,
        trailingHeader = {
            Box(
                Modifier.clip(CircleShape)
                    .background(colors.fill)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    if (connectedCount > 0) {
                        stringResource(R.string.ext_cc_devices_connected, connectedCount)
                    } else {
                        stringResource(R.string.ext_cc_devices_none)
                    },
                    color = colors.textSecondary,
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                )
            }
        },
        actions = {
            SheetActionButton(
                text = stringResource(R.string.ext_cc_bluetooth_settings),
                primary = false,
                onClick = onBluetoothSettings,
                modifier = Modifier.weight(1f),
            )
            SheetActionButton(
                text = stringResource(R.string.ext_cc_done),
                primary = true,
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            )
        },
    ) {
        if (audioOutputs.isNotEmpty()) {
            SheetSectionLabel(stringResource(R.string.ext_cc_audio_output))
            audioOutputs.forEach { device ->
                val isActive = device.id == activeOutputId
                // 蓝牙输出设备的标识就是它的地址
                val isPods = pods != null && device.id == pods.address
                val iconRes =
                    if (isPods) R.drawable.ic_ext_pods else outputIconRes(device.deviceType)
                SheetOptionRow(
                    title = device.name,
                    subtitle = outputSummary(device, isActive, pods?.takeIf { isPods }),
                    active = isActive,
                    showCheck = true,
                    onClick = { onSelectOutput(device) },
                    icon = { tint ->
                        Icon(
                            painterResource(iconRes),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = tint,
                        )
                    },
                )
            }
        }

        if (otherDevices.isNotEmpty()) {
            SheetSectionLabel(
                stringResource(R.string.ext_cc_other_devices),
                modifier = Modifier.padding(top = if (audioOutputs.isNotEmpty()) 8.dp else 0.dp),
            )
            otherDevices.forEach { item ->
                val connected =
                    item.type == DeviceItemType.CONNECTED_BLUETOOTH_DEVICE ||
                        item.type == DeviceItemType.ACTIVE_MEDIA_BLUETOOTH_DEVICE ||
                        item.type == DeviceItemType.AVAILABLE_MEDIA_BLUETOOTH_DEVICE
                val bitmap =
                    remember(item.iconWithDescription) {
                        runCatching {
                                item.iconWithDescription?.first?.toBitmap(
                                    width = 64,
                                    height = 64,
                                )?.asImageBitmap()
                            }
                            .getOrNull()
                    }
                SheetOptionRow(
                    title = item.deviceName,
                    subtitle = item.connectionSummary.ifBlank { null },
                    active = connected,
                    enabled = item.isEnabled,
                    onClick = { onOtherDeviceClick(item) },
                    icon = { tint ->
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap,
                                contentDescription = item.iconWithDescription?.second,
                                modifier = Modifier.size(20.dp),
                                colorFilter = ColorFilter.tint(tint),
                            )
                        } else {
                            Icon(
                                painterResource(R.drawable.ic_ext_bt),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = tint,
                            )
                        }
                    },
                    trailing = {
                        if (connected) {
                            Box(
                                Modifier.clip(CircleShape)
                                    .background(colors.fill)
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    stringResource(R.string.ext_cc_connected_short),
                                    color = colors.accentText,
                                    style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                                )
                            }
                        }
                    },
                )
            }
        }

        if (audioOutputs.isEmpty() && otherDevices.isEmpty()) {
            SheetHint(stringResource(R.string.ext_cc_devices_none))
        }
    }
}

/** 一行状态：是否在用，加上电量。 */
@Composable
private fun outputSummary(device: MediaDevice, isActive: Boolean, pods: Pods?): String? {
    val level = pods?.lowestLevel
    if (level == null) {
        return device.summary?.takeIf { it.isNotBlank() }
            ?: if (isActive) stringResource(R.string.ext_pods_in_use) else null
    }
    val status =
        stringResource(if (isActive) R.string.ext_pods_in_use else R.string.ext_pods_connected)
    return "$status · ${stringResource(R.string.ext_pods_battery, formatPercent(level / 100f))}"
}

private fun outputIconRes(type: Int): Int =
    when (type) {
        MediaDeviceType.TYPE_PHONE_DEVICE -> R.drawable.ic_ext_speaker
        MediaDeviceType.TYPE_CAST_DEVICE,
        MediaDeviceType.TYPE_CAST_GROUP_DEVICE,
        MediaDeviceType.TYPE_REMOTE_AUDIO_VIDEO_RECEIVER -> R.drawable.ic_ext_tile_cast
        MediaDeviceType.TYPE_BLUETOOTH_DEVICE,
        MediaDeviceType.TYPE_FAST_PAIR_BLUETOOTH_DEVICE,
        MediaDeviceType.TYPE_USB_C_AUDIO_DEVICE,
        MediaDeviceType.TYPE_3POINT5_MM_AUDIO_DEVICE -> R.drawable.ic_ext_headset
        else -> R.drawable.ic_ext_speaker
    }
