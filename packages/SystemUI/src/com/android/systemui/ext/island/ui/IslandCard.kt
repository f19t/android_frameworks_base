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

import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.systemui.ext.island.IslandAction
import com.android.systemui.ext.island.IslandColors
import com.android.systemui.ext.island.IslandIcon
import com.android.systemui.ext.island.IslandItem
import com.android.systemui.ext.island.IslandMedia
import com.android.systemui.ext.media.ExtPlayback
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.res.R
import kotlinx.coroutines.delay

/** 第一张卡片里摄像头开孔的位置。[gap] 是中间要让开的宽度，[centerY] 从卡片顶部算起。 */
@Immutable
internal data class CardCutout(val gap: Dp, val centerY: Dp)

/**
 * 展开后一张卡片的内容，不含底色。
 *
 * @param running 为 false 时不刷新播放进度。
 * @param cutout 没有开孔，或不是第一张卡片时为 null。
 */
@Composable
internal fun CardContent(item: IslandItem, running: Boolean, cutout: CardCutout? = null) {
    val pods = item.pods
    if (pods != null) {
        PodsCard(item, pods, cutout)
        return
    }
    val padding = IslandDimens.CardPadding
    val top = if (cutout != null) IslandDimens.CutoutInset else padding
    Column(Modifier.fillMaxWidth().padding(padding, top, padding, padding)) {
        val media = item.media
        if (media != null) {
            MediaCard(item, media, running)
            return@Column
        }
        CardHeader(item)
        if (item.progress != null) {
            ProgressRail(item.progress, Modifier.padding(top = 16.dp), item.progressSegments)
        }
        if (item.actions.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item.actions.forEach { ActionButton(it, Modifier.weight(1f)) }
            }
        }
    }
}

/** 各种卡片的标题行都一样：图标在左，标题居中，重点数字在右。 */
@Composable
private fun CardHeader(item: IslandItem) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconBadge(item)
        // 有进度的活动，标题里已经写了还要多久，不再重复一遍数字，标题放宽到两行
        val hasProgress = item.progress != null
        TitleBlock(
            item.title,
            item.subtitle,
            Modifier.weight(1f),
            titleLines = if (hasProgress) 2 else 1,
        )
        if (!hasProgress) {
            item.emphasis?.let {
                IslandTextView(it, EmphasisStyle.copy(color = item.accentTint))
            }
        }
    }
}

@Composable
private fun TitleBlock(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    titleLines: Int = 1,
) {
    Column(modifier) {
        Text(title, style = TitleStyle, maxLines = titleLines, overflow = TextOverflow.Ellipsis)
        Subtitle(subtitle)
    }
}

@Composable
private fun Subtitle(text: String?) {
    if (text.isNullOrBlank()) return
    Text(
        text,
        style = SubtitleStyle,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 2.dp),
    )
}

@Composable
private fun ProgressRail(
    progress: Float,
    modifier: Modifier = Modifier,
    segments: List<Int> = emptyList(),
) {
    val parts = if (segments.size in 2..MAX_SEGMENTS) segments else listOf(1)
    Canvas(modifier.fillMaxWidth().height(4.dp)) {
        val radius = CornerRadius(size.height / 2)
        val gap = SegmentGap.toPx()
        val room = size.width - gap * (parts.size - 1)
        val total = parts.sum().toFloat()
        val done = progress.coerceIn(0f, 1f) * total
        var start = 0f
        var x = 0f
        parts.forEach { length ->
            val width = room * length / total
            drawRoundRect(
                IslandColors.ButtonPressed,
                topLeft = Offset(x, 0f),
                size = Size(width, size.height),
                cornerRadius = radius,
            )
            val filled = width * ((done - start) / length).coerceIn(0f, 1f)
            if (filled > 0f) {
                drawRoundRect(
                    IslandColors.Blue,
                    topLeft = Offset(x, 0f),
                    size = Size(filled.coerceAtLeast(size.height).coerceAtMost(width), size.height),
                    cornerRadius = radius,
                )
            }
            start += length
            x += width + gap
        }
    }
}

@Composable
private fun ActionButton(action: IslandAction, modifier: Modifier = Modifier) {
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val color =
        when (action.style) {
            IslandAction.Style.Accept -> IslandColors.Accept
            IslandAction.Style.Reject -> IslandColors.Reject
            IslandAction.Style.Normal ->
                if (pressed) IslandColors.ButtonPressed else IslandColors.Button
        }
    Box(
        modifier
            .extPressScale()
            .height(44.dp)
            .clip(CircleShape)
            .background(color)
            .clickable(interaction, indication = null, role = Role.Button) {
                ExtHaptics.click(view)
                action.onClick()
            }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            action.label,
            style =
                TextStyle(
                    color =
                        if (action.style == IslandAction.Style.Normal) IslandColors.Text
                        else Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MediaCard(item: IslandItem, media: IslandMedia, running: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val art = media.artwork
        if (art != null) {
            Image(
                bitmap = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)),
            )
        } else {
            Box(
                Modifier.size(60.dp).background(item.badgeColor, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                IslandIconImage(IslandIcon.Symbol(R.drawable.ic_ext_note), Color.White, 32.dp)
            }
        }
        TitleBlock(item.title, item.subtitle, Modifier.weight(1f))
        if (media.onExternalDevice) {
            IslandIconImage(
                IslandIcon.Symbol(R.drawable.ic_ext_headset),
                IslandColors.Blue,
                IslandDimens.PillIcon,
            )
        }
    }

    var playback by remember(item.key) { mutableStateOf<ExtPlayback?>(null) }
    LaunchedEffect(media, running) {
        while (running) {
            playback = media.playback()
            if (!media.isPlaying) break
            delay(1000L)
        }
    }
    // 没有时长的内容，例如直播，不显示进度
    playback
        ?.takeIf { it.durationMs > 0 }
        ?.let {
            Row(
                Modifier.padding(top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(formatTime(it.positionMs), style = TimeStyle)
                ProgressRail(it.positionMs.toFloat() / it.durationMs, Modifier.weight(1f))
                Text(formatTime(it.durationMs), style = TimeStyle)
            }
        } ?: Spacer(Modifier.height(6.dp))

    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
    ) {
        MediaButton(R.drawable.ic_ext_prev, R.string.controls_media_button_prev, media.onPrevious)
        MediaButton(
            if (media.isPlaying) R.drawable.ic_ext_pause else R.drawable.ic_ext_play,
            if (media.isPlaying) R.string.controls_media_button_pause
            else R.string.controls_media_button_play,
            media.onPlayPause,
        )
        MediaButton(R.drawable.ic_ext_next, R.string.controls_media_button_next, media.onNext)
    }
}

@Composable
private fun MediaButton(@DrawableRes icon: Int, label: Int, onClick: (() -> Unit)?) {
    // 应用没有提供这个操作时留出空位，播放按钮保持居中
    if (onClick == null) {
        Spacer(Modifier.width(48.dp))
        return
    }
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        Modifier.extPressScale()
            .size(48.dp)
            .clip(CircleShape)
            .background(if (pressed) IslandColors.Button else Color.Transparent)
            .clickable(interaction, indication = null, role = Role.Button) {
                ExtHaptics.click(view)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon),
            contentDescription = stringResource(label),
            tint = IslandColors.Text,
            modifier = Modifier.size(28.dp),
        )
    }
}

private fun formatTime(ms: Long) = DateUtils.formatElapsedTime(ms.coerceAtLeast(0L) / 1000L)

private val TitleStyle =
    TextStyle(
        color = IslandColors.Text,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
    )
private val SubtitleStyle =
    TextStyle(color = IslandColors.TextSecondary, fontSize = 13.sp, lineHeight = 18.sp)
private val EmphasisStyle =
    TextStyle(
        color = IslandColors.Text,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = TABULAR,
    )
private val TimeStyle =
    TextStyle(
        color = IslandColors.TextSecondary,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontFeatureSettings = TABULAR,
    )
private val SegmentGap = 3.dp
/** 分得太细时间隔会比进度条还显眼，按一整段画。 */
private const val MAX_SEGMENTS = 12
