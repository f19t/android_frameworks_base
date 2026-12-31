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

package com.android.systemui.ext.sidebar

import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.res.R

/**
 * 侧边栏 Compose 面板（严格对齐 docs/视觉规范.md）：
 * - 宽 176dp，圆角 28dp，半透明卡片底色（关闭模糊时提高至 92% 不透明度）
 * - 「小窗打开」：每行 2 个，最多 10 个常用应用（48dp 图标）
 * - 「工具」：固定 4 项（2×2）：截屏上岛、截屏、录屏、锁屏
 * - 底部「编辑」按钮（高 40dp）
 */
@Composable
internal fun SidebarPanel(
    apps: List<String>,
    /** 没有设置常用应用，显示的是最近用过的。 */
    appsAreRecent: Boolean,
    blurEnabled: Boolean,
    onOpenApp: (String) -> Unit,
    onToolIslandCapture: () -> Unit,
    onToolScreenshot: () -> Unit,
    onToolRecord: () -> Unit,
    onToolLock: () -> Unit,
    onTransfer: (() -> Unit)?,
    onEdit: () -> Unit,
) {
    val colors = ExtColors.current
    val isDark = isSystemInDarkTheme()
    val panelColor =
        if (blurEnabled) {
            colors.glass
        } else {
            if (isDark) Color(0xEB2C3038) else Color(0xEBFFFFFF)
        }
    val view = LocalView.current
    val context = LocalContext.current
    val pm = context.packageManager

    val appEntries =
        remember(apps) {
            apps.mapNotNull { pkg ->
                try {
                    val info = pm.getApplicationInfo(pkg, 0)
                    val label = pm.getApplicationLabel(info).toString()
                    val icon = pm.getApplicationIcon(info).toImageBitmapOrNull(144)
                    Triple(pkg, label, icon)
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            }
        }

    Column(
        modifier =
            Modifier.width(176.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(panelColor)
                .border(1.dp, colors.outline, RoundedCornerShape(28.dp))
                .verticalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, top = 18.dp, bottom = 12.dp),
    ) {
        Text(
            text =
                stringResource(
                    if (appsAreRecent) R.string.ext_sidebar_recent_header
                    else R.string.ext_sidebar_apps_header
                ),
            color = colors.textSecondary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
        )
        if (appEntries.isEmpty()) {
            Text(
                text = stringResource(R.string.ext_sidebar_empty),
                color = colors.textSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                appEntries.chunked(2).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { (pkg, label, icon) ->
                            Column(
                                modifier =
                                    Modifier.weight(1f)
                                        .extPressScale()
                                        .clickable {
                                            ExtHaptics.click(view)
                                            onOpenApp(pkg)
                                        },
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    modifier =
                                        // 只有读不到图标时才垫底色，否则圆形图标四角会露出灰底
                                        Modifier.size(48.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(
                                                if (icon == null) colors.glassFill
                                                else Color.Transparent
                                            ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (icon != null) {
                                        Image(
                                            bitmap = icon,
                                            contentDescription = label,
                                            modifier = Modifier.size(48.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    text = label,
                                    color = colors.text,
                                    fontSize = 12.sp,
                                    lineHeight = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (row.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.ext_sidebar_tools_header),
            color = colors.textSecondary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
        )
        // 固定 2×2 四项工具：截屏上岛、截屏、录屏、锁屏
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ToolButton(
                    label = stringResource(R.string.ext_sidebar_tool_island),
                    iconRes = R.drawable.ic_ext_screenshot_island,
                    modifier = Modifier.weight(1f),
                    onClick = onToolIslandCapture,
                )
                ToolButton(
                    label = stringResource(R.string.ext_sidebar_tool_screenshot),
                    iconRes = R.drawable.ic_ext_screenshot,
                    modifier = Modifier.weight(1f),
                    onClick = onToolScreenshot,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ToolButton(
                    label = stringResource(R.string.ext_sidebar_tool_record),
                    iconRes = R.drawable.ic_ext_record,
                    modifier = Modifier.weight(1f),
                    onClick = onToolRecord,
                )
                ToolButton(
                    label = stringResource(R.string.ext_sidebar_tool_lock),
                    iconRes = R.drawable.ic_ext_lock,
                    modifier = Modifier.weight(1f),
                    onClick = onToolLock,
                )
            }
        }

        if (onTransfer != null) {
            Spacer(Modifier.height(14.dp))
            Box(
                modifier = Modifier.fillMaxWidth().height(44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(colors.glassFill)
                    .clickable {
                        ExtHaptics.click(view)
                        onTransfer()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.ext_sidebar_transfer), color = colors.text,
                    fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
        Spacer(Modifier.height(14.dp))
        Box(
            modifier =
                Modifier.fillMaxWidth()
                    .height(40.dp)
                    .extPressScale()
                    .clip(RoundedCornerShape(20.dp))
                    .background(colors.glassFill)
                    .clickable {
                        ExtHaptics.click(view)
                        onEdit()
                    },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.ext_sidebar_edit),
                color = colors.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun ToolButton(
    label: String,
    @DrawableRes iconRes: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    Column(
        modifier =
            modifier.extPressScale().clickable {
                ExtHaptics.click(view)
                onClick()
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape).background(colors.glassFill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = label,
                tint = colors.text,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            color = colors.text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun Drawable.toImageBitmapOrNull(sizePx: Int): ImageBitmap? =
    try {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        setBounds(0, 0, sizePx, sizePx)
        draw(canvas)
        bmp.asImageBitmap()
    } catch (_: Exception) {
        null
    }
