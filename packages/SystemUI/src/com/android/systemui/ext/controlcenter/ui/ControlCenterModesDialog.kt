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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.systemui.common.ui.compose.Icon as SysUiIcon
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R
import com.android.systemui.statusbar.policy.ui.dialog.viewmodel.ModesDialogViewModel

/** 勿扰和其他模式的底部弹窗。数据和点击都用系统的，这里只换外观，由系统的模式弹窗调用。 */
@Composable
fun ControlCenterModesSheet(
    viewModel: ModesDialogViewModel,
    onMoreSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val modes by viewModel.tiles.collectAsStateWithLifecycle(emptyList())

    ControlCenterBottomSheet(
        title = stringResource(R.string.ext_cc_dnd),
        onDismiss = onDismiss,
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
        modes.forEach { mode ->
            SheetOptionRow(
                title = mode.text,
                subtitle = mode.subtext,
                active = mode.enabled,
                showCheck = true,
                onClick = mode.onClick,
                icon = { tint ->
                    SysUiIcon(
                        icon = mode.icon,
                        modifier = Modifier.size(20.dp),
                        tint = tint,
                    )
                },
                trailing = {
                    // 系统弹窗靠长按进入单个模式的设置，看不出来，这里放一个按钮
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).clickable(role = Role.Button) {
                            ExtHaptics.click(view)
                            mode.onLongClick()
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
}
