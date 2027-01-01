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

package com.android.systemui.ext.island.ui

import android.os.SystemClock
import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.android.systemui.ext.island.IslandColors
import com.android.systemui.ext.island.IslandIcon
import com.android.systemui.ext.island.IslandItem
import com.android.systemui.ext.island.IslandKind
import com.android.systemui.ext.island.IslandText
import com.android.systemui.res.R
import kotlin.math.max
import kotlinx.coroutines.delay

object IslandDimens {
    val PillHeight = 34.dp
    val PillPadding = 10.dp
    val PillIcon = 21.dp
    val PillArt = 22.dp
    val PillGap = 30.dp
    val SecondaryGap = 6.dp
    val CardMargin = 16.dp
    val CardTop = 12.dp
    val CardGap = 8.dp
    val CardRadius = 32.dp
    val CardPadding = 18.dp
    /** 第一张卡片顶部留给摄像头开孔的高度。 */
    val CutoutInset = 46.dp
}

/**
 * 收起时的内容。左右两边等宽，中间留出 [gap] 避开摄像头开孔，这样开孔始终在胶囊正中。
 *
 * 右侧没有内容、屏幕中间也没有开孔时，收窄到只包住图标。
 */
@Composable
internal fun PillContent(
    item: IslandItem,
    gap: Dp,
    hasCutout: Boolean,
    modifier: Modifier = Modifier,
) {
    Layout(
        content = {
            Box { PillLeading(item) }
            Box { PillTrailing(item) }
        },
        modifier = modifier,
    ) { measurables, _ ->
        val height = IslandDimens.PillHeight.roundToPx()
        val padding = IslandDimens.PillPadding.roundToPx()
        val leading = measurables[0].measure(Constraints(maxHeight = height))
        val trailing =
            measurables[1].measure(
                Constraints(maxWidth = MaxTrailingWidth.roundToPx(), maxHeight = height)
            )
        if (trailing.width == 0 && !hasCutout) {
            val narrow = leading.width + padding * 2
            return@Layout layout(narrow, height) {
                leading.place(padding, (height - leading.height) / 2)
            }
        }
        // 电量环是圆的，离胶囊右端与上下一样远才匀称
        val end = if (item.pods?.pill != null) (height - trailing.height) / 2 else padding
        val side = max(leading.width, trailing.width)
        val width = side * 2 + gap.roundToPx() + padding * 2
        layout(width, height) {
            leading.place(padding, (height - leading.height) / 2)
            trailing.place(width - end - trailing.width, (height - trailing.height) / 2)
        }
    }
}

/** 次要活动只显示图标。 */
@Composable
internal fun SecondaryContent(item: IslandItem, modifier: Modifier = Modifier) {
    Box(modifier.size(IslandDimens.PillHeight), contentAlignment = Alignment.Center) {
        PillLeading(item)
    }
}

@Composable
private fun PillLeading(item: IslandItem) {
    if (item.pods?.pill != null) {
        PodsPair()
        return
    }
    val art = item.media?.artwork
    if (art != null) {
        Image(
            bitmap = art,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(IslandDimens.PillArt).clip(RoundedCornerShape(7.dp)),
        )
    } else {
        val shape =
            if (item.icon is IslandIcon.App) Modifier.clip(RoundedCornerShape(6.dp)) else Modifier
        IslandIconImage(
            item.icon,
            item.iconTint ?: item.accentTint,
            IslandDimens.PillIcon,
            shape,
        )
    }
}

@Composable
private fun PillTrailing(item: IslandItem) {
    val media = item.media
    val trailing = item.trailing
    val battery = item.pods?.pill
    when {
        battery != null -> PodsPillBattery(battery)
        media != null -> PlayingBars(media.isPlaying, item.accentTint)
        trailing != null ->
            IslandTextView(
                trailing,
                TextStyle(
                    color = item.accentTint,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = TABULAR,
                ),
            )
    }
}

@Composable
internal fun IslandIconImage(
    icon: IslandIcon,
    tint: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    when (icon) {
        is IslandIcon.Symbol ->
            Icon(
                painter = painterResource(icon.res),
                contentDescription = null,
                tint = tint,
                modifier = modifier.size(size),
            )
        is IslandIcon.App -> {
            val bitmap = remember(icon.drawable) { icon.drawable.toBitmap(ICON_PX, ICON_PX) }
            Image(
                bitmap = remember(bitmap) { bitmap.asImageBitmap() },
                contentDescription = null,
                modifier = modifier.size(size),
            )
        }
    }
}

@Composable
internal fun IslandTextView(text: IslandText, style: TextStyle, modifier: Modifier = Modifier) {
    val value = rememberIslandText(text) ?: return
    Text(
        text = value,
        style = style,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** 计时类内容会自己走动，倒计时到点后显示“时间到”。 */
@Composable
internal fun rememberIslandText(text: IslandText): String? =
    when (text) {
        is IslandText.Plain -> text.text.ifBlank { null }
        is IslandText.Clock -> {
            val seconds by
                produceState(clockSeconds(text), text) {
                    while (true) {
                        value = clockSeconds(text)
                        if (text.countDown && value < 0) break
                        // 等到下一次跳秒，多等 3 毫秒避免落在边界上
                        val offset = (SystemClock.elapsedRealtime() - text.zeroElapsedMs).mod(1000L)
                        delay(1000L - offset + 3L)
                    }
                }
            when {
                seconds >= 0 -> DateUtils.formatElapsedTime(seconds)
                text.countDown -> stringResource(R.string.ext_island_time_up)
                else -> null
            }
        }
        is IslandText.Until -> {
            val minutes by
                produceState(minutesUntil(text), text) {
                    while (true) {
                        value = minutesUntil(text)
                        delay(MINUTE_REFRESH_MS)
                    }
                }
            if (minutes < 0) stringResource(R.string.ext_island_time_up)
            else stringResource(R.string.ext_island_minutes, minutes)
        }
    }

private fun clockSeconds(clock: IslandText.Clock): Long {
    val now = SystemClock.elapsedRealtime()
    val ms = if (clock.countDown) clock.zeroElapsedMs - now else now - clock.zeroElapsedMs
    return Math.floorDiv(ms, 1000L)
}

private fun minutesUntil(until: IslandText.Until): Long =
    Math.floorDiv(until.timeMs - System.currentTimeMillis() + 59_999L, 60_000L)

/**
 * 正在播放的示意条。胶囊会一直停留在状态栏上，逐帧动画会让屏幕无法降低刷新率，所以每秒只变几次。
 */
@Composable
private fun PlayingBars(playing: Boolean, color: Color) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(playing) {
        while (playing) {
            delay(BAR_STEP_MS)
            step = (step + 1) % BAR_LEVELS.size
        }
    }
    Canvas(Modifier.size(width = 19.dp, height = 16.dp)) {
        val bar = 3.dp.toPx()
        val gap = (size.width - bar * BARS) / (BARS - 1)
        repeat(BARS) { i ->
            val level = if (playing) BAR_LEVELS[(step + i * 3) % BAR_LEVELS.size] else 0.3f
            val h = size.height * level
            drawRoundRect(
                color = color,
                topLeft = Offset(i * (bar + gap), (size.height - h) / 2),
                size = Size(bar, h),
                cornerRadius = CornerRadius(bar / 2),
            )
        }
    }
}

@Composable
internal fun IconBadge(item: IslandItem, modifier: Modifier = Modifier) {
    val icon = item.icon
    if (icon is IslandIcon.App) {
        IslandIconImage(icon, Color.Unspecified, 48.dp, modifier.clip(RoundedCornerShape(14.dp)))
    } else {
        Box(
            modifier.size(48.dp).background(item.badgeColor, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            IslandIconImage(icon, Color.White, 28.dp)
        }
    }
}

internal val IslandItem.isMedia: Boolean
    get() = kind == IslandKind.Media && media != null

internal const val TABULAR = "tnum"
private val MaxTrailingWidth = 76.dp
private const val ICON_PX = 144
private const val BARS = 4
private const val BAR_STEP_MS = 160L
private const val MINUTE_REFRESH_MS = 15_000L
private val BAR_LEVELS = floatArrayOf(0.35f, 0.6f, 0.95f, 0.7f, 0.45f, 0.8f, 1f, 0.55f)
