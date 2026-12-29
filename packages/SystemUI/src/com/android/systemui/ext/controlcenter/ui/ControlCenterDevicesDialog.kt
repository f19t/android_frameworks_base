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
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.res.R
import kotlin.math.roundToInt

/**
 * 「我的设备」融合底部弹窗：
 * - 上方「音频输出」：实时列出扬声器、耳机、蓝牙与投屏输出，当前项展开内嵌音量滑块；
 * - 下方「其他设备」：展示未归入音频输出的蓝牙外设与已保存设备。
 */
@Composable
fun ControlCenterDevicesSheet(
    connectedCount: Int,
    audioOutputs: List<MediaDevice>,
    activeOutputId: String?,
    otherDevices: List<DeviceItem>,
    onSelectOutput: (MediaDevice) -> Unit,
    onAdjustOutputVolume: (MediaDevice, Int) -> Unit,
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
                val iconRes = outputIconRes(device.deviceType)
                val maxVol = device.maxVolume
                if (isActive && !device.isVolumeFixed && maxVol > 0) {
                    var currentVol by remember(device.id, device.currentVolume) {
                        mutableIntStateOf(device.currentVolume)
                    }
                    val fraction = (currentVol.toFloat() / maxVol).coerceIn(0f, 1f)
                    val pct = (fraction * 100f).roundToInt()
                    val summary =
                        buildString {
                            if (!device.summary.isNullOrBlank()) {
                                append(device.summary)
                                append(" · ")
                            }
                            append(stringResource(R.string.ext_cc_volume))
                            append(" ")
                            append(pct)
                            append("%")
                        }
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(colors.fill)
                            .padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 12.dp)
                    ) {
                        SheetOptionRow(
                            title = device.name,
                            subtitle = summary,
                            active = true,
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
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            horizontalArrangement = spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_ext_vol),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = colors.textSecondary,
                            )
                            SheetFlatSlider(
                                value = fraction,
                                onChange = { level ->
                                    val target = (level * maxVol).roundToInt()
                                    if (target != currentVol) {
                                        currentVol = target
                                        onAdjustOutputVolume(device, target)
                                    }
                                },
                                onFinished = { level ->
                                    val target = (level * maxVol).roundToInt()
                                    currentVol = target
                                    onAdjustOutputVolume(device, target)
                                },
                                steps = (maxVol - 1).coerceAtLeast(0),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                } else {
                    SheetOptionRow(
                        title = device.name,
                        subtitle = device.summary?.takeIf { it.isNotBlank() },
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
