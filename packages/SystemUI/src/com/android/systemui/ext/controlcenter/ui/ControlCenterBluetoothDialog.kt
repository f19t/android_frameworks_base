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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.android.systemui.bluetooth.qsdialog.DeviceItem
import com.android.systemui.bluetooth.qsdialog.DeviceItemType
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R

/** 蓝牙详情底部弹窗：标题 + 开关 + 设备列表 + 配对新设备 + 更多设置 / 完成。 */
@Composable
fun ControlCenterBluetoothSheet(
    enabled: Boolean,
    devices: List<DeviceItem>,
    onToggleBluetooth: (Boolean) -> Unit,
    onDeviceClick: (DeviceItem) -> Unit,
    onDeviceSettingsClick: (DeviceItem) -> Unit,
    onPairNewDevice: () -> Unit,
    onMoreSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ExtColors.current
    val view = LocalView.current

    ControlCenterBottomSheet(
        title = stringResource(R.string.ext_cc_bluetooth),
        onDismiss = onDismiss,
        trailingHeader = {
            SheetSwitch(
                checked = enabled,
                onCheckedChange = onToggleBluetooth,
            )
        },
        actions = {
            SheetActionButton(
                text = stringResource(R.string.ext_cc_more_settings),
                primary = false,
                onClick = onMoreSettings,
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
        if (!enabled) {
            SheetHint(stringResource(R.string.ext_cc_bluetooth_off))
            return@ControlCenterBottomSheet
        }
        if (devices.isEmpty()) {
            SheetHint(stringResource(R.string.ext_cc_bluetooth_empty))
        } else {
            devices.forEach { item ->
                val isActive = item.type == DeviceItemType.ACTIVE_MEDIA_BLUETOOTH_DEVICE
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
                    active = isActive,
                    showCheck = true,
                    enabled = item.isEnabled,
                    onClick = { onDeviceClick(item) },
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
                        Box(
                            Modifier.size(34.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) {
                                    ExtHaptics.click(view)
                                    onDeviceSettingsClick(item)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_ext_gear),
                                contentDescription = stringResource(R.string.ext_cc_settings),
                                modifier = Modifier.size(18.dp),
                                tint = colors.textSecondary,
                            )
                        }
                    },
                )
            }
        }
        SheetOptionRow(
            title = stringResource(R.string.ext_cc_pair_new_device),
            onClick = onPairNewDevice,
            icon = { tint ->
                Icon(
                    painterResource(R.drawable.ic_ext_plus),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = tint,
                )
            },
        )
    }
}
