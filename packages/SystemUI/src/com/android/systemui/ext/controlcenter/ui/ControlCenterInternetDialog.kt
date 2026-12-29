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

import android.text.Html
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R
import com.android.wifitrackerlib.WifiEntry

data class WlanDialogState(
    val wifiEnabled: Boolean = false,
    val canConfigWifi: Boolean = true,
    val isDeviceLocked: Boolean = false,
    val isScanning: Boolean = false,
    val connectedEntry: WifiEntry? = null,
    val wifiEntries: List<WifiEntry> = emptyList(),
)

/** 纯 WLAN 极简版底部弹窗：标题 + 开关 + 附近网络列表 + 更多设置 / 完成。 */
@Composable
fun ControlCenterInternetSheet(
    state: WlanDialogState,
    onToggleWifi: (Boolean) -> Unit,
    onEntryClick: (WifiEntry) -> Unit,
    onEntrySettingsClick: (WifiEntry) -> Unit,
    onMoreSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ExtColors.current
    val view = LocalView.current

    ControlCenterBottomSheet(
        title = stringResource(R.string.ext_cc_wlan),
        onDismiss = onDismiss,
        trailingHeader = {
            SheetSwitch(
                checked = state.wifiEnabled,
                enabled = state.canConfigWifi,
                onCheckedChange = onToggleWifi,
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
        when {
            state.isDeviceLocked -> {
                SheetHint(stringResource(R.string.ext_cc_unlock_to_view_networks))
            }
            !state.wifiEnabled -> {
                SheetHint(stringResource(R.string.ext_cc_wifi_off))
            }
            state.connectedEntry == null && state.wifiEntries.isEmpty() -> {
                SheetHint(
                    stringResource(
                        if (state.isScanning) R.string.ext_cc_wifi_searching
                        else R.string.ext_cc_wifi_empty
                    )
                )
            }
            else -> {
                state.connectedEntry?.let { entry ->
                    WlanEntryRow(
                        entry = entry,
                        active = true,
                        onClick = { onEntryClick(entry) },
                        onSettingsClick = {
                            ExtHaptics.click(view)
                            onEntrySettingsClick(entry)
                        },
                    )
                }
                state.wifiEntries.forEach { entry ->
                    WlanEntryRow(
                        entry = entry,
                        active = false,
                        onClick = { onEntryClick(entry) },
                        onSettingsClick =
                            if (entry.isSaved) {
                                {
                                    ExtHaptics.click(view)
                                    onEntrySettingsClick(entry)
                                }
                            } else {
                                null
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun WlanEntryRow(
    entry: WifiEntry,
    active: Boolean,
    onClick: () -> Unit,
    onSettingsClick: (() -> Unit)?,
) {
    val colors = ExtColors.current
    val summary =
        Html.fromHtml(entry.getSummary(false).orEmpty(), Html.FROM_HTML_MODE_LEGACY).toString()
    val locked =
        !active &&
            entry.security != WifiEntry.SECURITY_NONE &&
            entry.security != WifiEntry.SECURITY_OWE
    SheetOptionRow(
        title = entry.title.orEmpty(),
        subtitle = summary.ifBlank { null },
        active = active,
        showCheck = true,
        onClick = onClick,
        icon = { tint ->
            Icon(
                painterResource(R.drawable.ic_ext_wifi),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = tint,
            )
        },
        trailing = {
            if (locked) {
                Icon(
                    painterResource(R.drawable.ic_ext_lock),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = colors.textSecondary,
                )
            } else if (onSettingsClick != null) {
                Box(
                    Modifier.size(34.dp)
                        .clip(CircleShape)
                        .background(colors.fill.copy(alpha = 0f))
                        .clickable(role = Role.Button, onClick = onSettingsClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_ext_gear),
                        contentDescription = stringResource(R.string.ext_cc_settings),
                        modifier = Modifier.size(18.dp),
                        tint = colors.textSecondary,
                    )
                }
            }
        },
    )
}

@Composable
internal fun SheetHint(text: String) {
    Text(
        text,
        color = ExtColors.current.textSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 28.dp),
        style = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
    )
}
