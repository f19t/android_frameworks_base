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

package com.android.systemui.ext.volume.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.extPressScale
import java.text.NumberFormat

/** 贴近屏幕底部的弹窗。点卡片以外的地方关闭。 */
@Composable
fun BottomCard(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val colors = ExtColors.current
    Box(
        Modifier.fillMaxSize()
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 28.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.widthIn(max = MAX_WIDTH)
                .fillMaxWidth()
                // 点在卡片空白处不关闭
                .pointerInput(Unit) { detectTapGestures {} }
                .clip(RoundedCornerShape(32.dp))
                .background(colors.sheet)
                .semantics { paneTitle = title }
                .padding(start = 20.dp, top = 26.dp, end = 20.dp, bottom = 20.dp)
        ) {
            Text(
                title,
                Modifier.fillMaxWidth(),
                color = colors.text,
                textAlign = TextAlign.Center,
                style = text(19, 26, FontWeight.SemiBold),
            )
            content()
        }
    }
}

/** 一行音量：左边图标，右边名称、百分比和滑块。 */
@Composable
fun LevelRow(
    label: String,
    value: Float,
    onChange: (Float) -> Unit,
    onFinished: (Float) -> Unit,
    enabled: Boolean = true,
    /** 不能调节的原因，代替百分比显示。 */
    message: String? = null,
    steps: Int = 0,
    description: String = label,
    icon: @Composable () -> Unit,
) {
    val colors = ExtColors.current
    val percent = NumberFormat.getPercentInstance().format(value)
    Row(
        Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f),
        horizontalArrangement = spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Column(Modifier.weight(1f), spacedBy(6.dp)) {
            Row(horizontalArrangement = spacedBy(12.dp)) {
                Text(
                    label,
                    Modifier.weight(1f).alignByBaseline(),
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = text(16, 22, FontWeight.Medium),
                )
                Text(
                    if (enabled) percent else message ?: percent,
                    Modifier.alignByBaseline(),
                    color = colors.textSecondary,
                    maxLines = 1,
                    style = text(14, 22, FontWeight.Normal).copy(fontFeatureSettings = "tnum"),
                )
            }
            FlatSlider(
                value,
                description,
                onChange,
                onFinished,
                enabled = enabled,
                state = if (enabled) percent else message ?: percent,
                steps = steps,
            )
        }
    }
}

/** 弹窗底部并排的两个按钮。 */
@Composable
fun CardButtons(
    secondary: String,
    onSecondary: () -> Unit,
    primary: String,
    onPrimary: () -> Unit,
) {
    val colors = ExtColors.current
    Row(horizontalArrangement = spacedBy(12.dp)) {
        CardButton(secondary, colors.fill, colors.text, onSecondary, Modifier.weight(1f))
        CardButton(primary, colors.accent, Color.White, onPrimary, Modifier.weight(1f))
    }
}

@Composable
private fun CardButton(
    label: String,
    background: Color,
    content: Color,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Box(
        modifier
            .extPressScale()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = content, maxLines = 1, style = text(16, 22, FontWeight.Medium))
    }
}

private fun text(size: Int, lineHeight: Int, weight: FontWeight) =
    TextStyle(fontSize = size.sp, lineHeight = lineHeight.sp, fontWeight = weight)

private val MAX_WIDTH = 480.dp
