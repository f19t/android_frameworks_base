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

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement.SpaceBetween
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.android.systemui.ext.media.ExtMedia
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.ExtMotion
import com.android.systemui.ext.ui.InteractiveVerticalSlider
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.res.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** 控制中心的尺寸，来自主仓库 docs/视觉规范.md。 */
object ControlCenterDimens {
    val Gap = 12.dp
    val RowHeight = 72.dp
    val TileCircle = 64.dp
    val TileIcon = 30.dp
    /** 亮度和音量滑块的宽度，比一列窄，省下的宽度给媒体卡片。 */
    val SliderWidth = 60.dp
    /** 横屏或大屏幕上不铺满，否则滑块和卡片会过宽。 */
    val MaxWidth = 480.dp
    const val Columns = 4
}

/** 一个磁贴的显示内容。点击由 [ControlCenterTiles] 的实现处理。 */
@Immutable
data class TileUi(
    val label: String,
    val secondary: String,
    val active: Boolean,
    val available: Boolean,
    val description: String = label,
    val stateDescription: String = "",
    val toggleable: Boolean = true,
    /** 圆点和卡片可以分别点击：点圆点切换开关，点卡片打开列表。 */
    val dualTarget: Boolean = false,
    /** 长按能否打开设置页。有些磁贴没有设置页，对它们调用长按会让 SystemUI 崩溃。 */
    val hasSettings: Boolean = true,
)

/** 磁贴的图标和点击，由调用处接到系统的磁贴上。 */
interface TileSlot {
    @Composable fun state(): TileUi

    @Composable fun Icon(tint: Color, size: Dp)

    /** 画出底色，并作为打开弹窗时动画的起点。 */
    @Composable
    fun Container(
        color: () -> Color,
        shape: Shape,
        modifier: Modifier,
        content: @Composable (TileActions) -> Unit,
    )
}

@Immutable
class TileActions(val onClick: () -> Unit, val onToggle: () -> Unit, val onLongClick: () -> Unit)

enum class Ringer(val icon: Int, val label: Int) {
    Ring(R.drawable.ic_ext_bell, R.string.ext_cc_ring),
    Vibrate(R.drawable.ic_ext_vibrate, R.string.ext_cc_vibrate),
    Silent(R.drawable.ic_ext_belloff, R.string.ext_cc_silent),
}

/**
 * 选出放在顶部的两个大磁贴：网络和蓝牙。用户移除了其中一个时，用后面的磁贴补上。
 *
 * 磁贴的顺序和增减仍由系统的编辑页决定。
 */
internal fun <T> splitTiles(tiles: List<T>, spec: (T) -> String): Pair<List<T>, List<T>> {
    val network =
        tiles.firstOrNull { spec(it) == "internet" } ?: tiles.firstOrNull { spec(it) == "wifi" }
    val bluetooth = tiles.firstOrNull { spec(it) == "bt" }
    val chosen = listOfNotNull(network, bluetooth)
    val primary = (chosen + (tiles - chosen.toSet())).take(PRIMARY_COUNT)
    return primary to (tiles - primary.toSet())
}

/** 一个滑块的值和操作，值从 0 到 1。 */
@Immutable
class SliderUi(
    val value: Float,
    val onChange: (Float) -> Unit,
    val onFinished: (Float) -> Unit,
    val onBlocked: (() -> Unit)? = null,
    /** 两端之间还有几级，0 表示连续。 */
    val steps: Int = 0,
    /** 参数是滑块在屏幕上的位置和当前的值。 */
    val onLongPress: ((Rect, Float) -> Unit)? = null,
)

/**
 * 控制中心的全部内容。
 *
 * @param progress 展开程度，从 0 到 1，跟着手指变化。各行按它依次出现。
 * @param listening 面板是否看得见，看不见时不刷新播放进度。
 * @param brightness 为空时不显示亮度，例如面板在外接屏幕上。
 * @param activePodsName 声音正从 AirPods 播放时是它的名称，这时相关的图标都换成耳机。
 */
@Composable
fun ControlCenterLayout(
    progress: () -> Float,
    listening: () -> Boolean,
    time: String,
    date: String,
    onEdit: () -> Unit,
    settingsButton: @Composable (Modifier) -> Unit,
    primaryTiles: List<TileSlot>,
    tiles: List<TileSlot>,
    media: ExtMedia?,
    brightness: SliderUi?,
    volume: SliderUi,
    connectedDevices: Int,
    onDevices: () -> Unit,
    ringer: Ringer,
    onRinger: (Ringer) -> Unit,
    modifier: Modifier = Modifier,
    activeDeviceName: String? = null,
    activePodsName: String? = null,
) {
    val tileRows = tiles.chunked(ControlCenterDimens.Columns)
    val rowCount = FIXED_ROWS + tileRows.size
    fun Modifier.row(index: Int) = appear(index, rowCount, progress)

    Column(
        modifier.widthIn(max = ControlCenterDimens.MaxWidth).fillMaxWidth(),
        verticalArrangement = spacedBy(ControlCenterDimens.Gap),
    ) {
        Header(time, date, onEdit, settingsButton, Modifier.row(0))
        if (primaryTiles.isNotEmpty()) {
            CardRow(Modifier.row(1)) {
                primaryTiles.forEach { WideTile(it, Modifier.weight(1f).fillMaxHeight()) }
                // 只剩一个时保持半宽，不拉长
                if (primaryTiles.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Row(
            Modifier.row(2)
                .heightIn(min = ControlCenterDimens.RowHeight * 2 + ControlCenterDimens.Gap)
                .height(IntrinsicSize.Min),
            horizontalArrangement = spacedBy(ControlCenterDimens.Gap),
        ) {
            MediaCard(media, listening, Modifier.weight(1f).fillMaxHeight())
            if (brightness != null) {
                Slider(brightness, R.string.ext_cc_brightness) { tint, progress ->
                    DynamicSunIcon(tint, progress)
                }
            }
            Slider(volume, R.string.ext_cc_volume) { tint, _ ->
                VolumeIcon(tint, muted = volume.value <= 0f, onPods = activePodsName != null)
            }
        }
        CardRow(Modifier.row(3)) {
            DevicesCard(
                connected = connectedDevices,
                activeDeviceName = activePodsName ?: activeDeviceName,
                onPods = activePodsName != null,
                onClick = onDevices,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            RingerCard(ringer, onRinger, Modifier.weight(1f).fillMaxHeight())
        }
        tileRows.forEachIndexed { index, row ->
            Row(
                Modifier.row(FIXED_ROWS + index).padding(top = if (index == 0) 6.dp else 0.dp),
                horizontalArrangement = spacedBy(ControlCenterDimens.Gap),
            ) {
                row.forEach { RoundTile(it, Modifier.weight(1f)) }
                repeat(ControlCenterDimens.Columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** 从上到下依次出现：每行晚 6%，缓出落下并快速淡入，全部跟着 [progress]。 */
private fun Modifier.appear(index: Int, count: Int, progress: () -> Float) = graphicsLayer {
    // 行数很多时缩短间隔，保证最后一行也有足够的时间出现
    val delay = minOf(ROW_DELAY, MAX_TOTAL_DELAY / count) * index
    val total = minOf(ROW_DELAY, MAX_TOTAL_DELAY / count) * (count - 1)
    val q = ((progress() - delay) / (1f - total)).coerceIn(0f, 1f)
    val e = 1f - (1f - q) * (1f - q)
    alpha = (q * 1.5f).coerceIn(0f, 1f)
    translationY = -(24.dp + 8.dp * index).toPx() * (1f - e)
    scaleX = 0.9f + 0.1f * e
    scaleY = scaleX
}

@Composable
private fun CardRow(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    // 字体放大后卡片跟着变高
    Row(
        modifier.heightIn(min = ControlCenterDimens.RowHeight).height(IntrinsicSize.Min),
        horizontalArrangement = spacedBy(ControlCenterDimens.Gap),
        content = content,
    )
}

@Composable
private fun Header(
    time: String,
    date: String,
    onEdit: () -> Unit,
    settingsButton: @Composable (Modifier) -> Unit,
    modifier: Modifier,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    Row(
        modifier.padding(start = 6.dp, end = 6.dp, bottom = 4.dp),
        horizontalArrangement = spacedBy(ControlCenterDimens.Gap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), horizontalArrangement = spacedBy(10.dp)) {
            Text(
                time,
                Modifier.alignByBaseline(),
                color = colors.text,
                maxLines = 1,
                style = text(32, 42, FontWeight.SemiBold).copy(fontFeatureSettings = "tnum"),
            )
            Text(
                date,
                Modifier.alignByBaseline(),
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = text(14, 20, FontWeight.Medium),
            )
        }
        Box(
            Modifier.extPressScale()
                .size(HEADER_BUTTON)
                .clip(CircleShape)
                .background(colors.glass)
                .clickable(role = Role.Button) {
                    ExtHaptics.click(view)
                    onEdit()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_ext_edit),
                stringResource(R.string.ext_cc_edit),
                Modifier.size(HEADER_ICON),
                tint = colors.text,
            )
        }
        settingsButton(Modifier.extPressScale().size(HEADER_BUTTON))
    }
}

/** 顶部设置按钮里的图标，底色由调用处的动画容器画。 */
@Composable
fun SettingsIcon() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(
            painterResource(R.drawable.ic_ext_gear),
            stringResource(R.string.ext_cc_settings),
            Modifier.size(HEADER_ICON),
            tint = ExtColors.current.text,
        )
    }
}

@Composable
private fun WideTile(slot: TileSlot, modifier: Modifier) {
    val colors = ExtColors.current
    val view = LocalView.current
    val tile = slot.state()
    slot.Container(
        { colors.glass },
        CARD_SHAPE,
        modifier.blockTaps().extPressScale(tile.available),
    ) { actions ->
        Row(
            Modifier.fillMaxSize()
                // Container 只按形状画底色，不裁剪内容，按压效果要自己裁
                .clip(CARD_SHAPE)
                .combinedClickable(
                    enabled = tile.available,
                    role = Role.Button,
                    onLongClick =
                        if (tile.hasSettings) {
                            {
                                ExtHaptics.longPress(view)
                                actions.onLongClick()
                            }
                        } else {
                            null
                        },
                    onClick = {
                        ExtHaptics.click(view)
                        actions.onClick()
                    },
                )
                .tileSemantics(tile, toggleable = tile.toggleable && !tile.dualTarget)
                .alpha(if (tile.available) 1f else DISABLED_ALPHA)
                .padding(start = 10.dp, end = 12.dp),
            horizontalArrangement = spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val color by
                animateColorAsState(
                    if (tile.active) colors.accent else colors.iconOff,
                    ExtMotion.fade(),
                    label = "bubble",
                )
            Box(
                Modifier.size(BUBBLE)
                    .clip(CircleShape)
                    .background(color)
                    .then(
                        if (tile.dualTarget && tile.available) {
                            Modifier.clickable {
                                    ExtHaptics.toggle(view, !tile.active)
                                    actions.onToggle()
                                }
                                .tileSemantics(tile, toggleable = true)
                        } else {
                            Modifier
                        }
                    ),
                contentAlignment = Alignment.Center,
            ) {
                slot.Icon(Color.White, ControlCenterDimens.TileIcon)
            }
            // 蓝牙等磁贴没有连接时系统不给说明，补上开关状态，与旁边的卡片一致
            val status =
                when {
                    tile.secondary.isNotEmpty() || !tile.available -> tile.secondary
                    tile.active -> stringResource(R.string.ext_cc_on)
                    else -> stringResource(R.string.ext_cc_off)
                }
            Labels(tile.label, status)
        }
    }
}

@Composable
private fun RoundTile(slot: TileSlot, modifier: Modifier) {
    val colors = ExtColors.current
    val view = LocalView.current
    val tile = slot.state()
    val color by
        animateColorAsState(
            if (tile.active) colors.accent else colors.glass,
            ExtMotion.fade(),
            label = "tile",
        )
    // 文字标签和圆形图标是同一个按钮，点文字也要有反应
    var labelClick by remember { mutableStateOf<(() -> Unit)?>(null) }
    Column(
        // 按钮两侧也算按钮，点偏了不会退出控制中心
        modifier.blockTaps().alpha(if (tile.available) 1f else DISABLED_ALPHA),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = spacedBy(6.dp),
    ) {
        slot.Container(
            { color },
            CircleShape,
            Modifier.size(ControlCenterDimens.TileCircle).extPressScale(tile.available),
        ) { actions ->
            val onClick = {
                if (tile.toggleable || tile.dualTarget) {
                    ExtHaptics.toggle(view, !tile.active)
                } else {
                    ExtHaptics.click(view)
                }
                if (tile.dualTarget) actions.onToggle() else actions.onClick()
            }
            SideEffect { labelClick = onClick }
            Box(
                Modifier.fillMaxSize()
                    .clip(CircleShape)
                    .combinedClickable(
                        enabled = tile.available,
                        role = Role.Button,
                        // 圆形按钮只有一个点击区域：有列表的磁贴，点一下切换，长按打开列表
                        onLongClick =
                            if (tile.dualTarget) {
                                {
                                    ExtHaptics.longPress(view)
                                    actions.onClick()
                                }
                            } else if (tile.hasSettings) {
                                {
                                    ExtHaptics.longPress(view)
                                    actions.onLongClick()
                                }
                            } else {
                                null
                            },
                        onClick = onClick,
                    )
                    .tileSemantics(tile, tile.toggleable),
                contentAlignment = Alignment.Center,
            ) {
                slot.Icon(
                    if (tile.active) Color.White else colors.text,
                    ControlCenterDimens.TileIcon,
                )
            }
        }
        Text(
            tile.label,
            // 只接触摸，读屏软件仍只读上面的圆形按钮
            Modifier.fillMaxWidth().pointerInput(tile.available) {
                if (tile.available) detectTapGestures { labelClick?.invoke() }
            },
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = text(12, 17, FontWeight.Medium),
        )
    }
}

private fun Modifier.tileSemantics(tile: TileUi, toggleable: Boolean) = semantics {
    contentDescription = tile.description
    if (tile.stateDescription.isNotEmpty()) stateDescription = tile.stateDescription
    if (toggleable) toggleableState = ToggleableState(tile.active)
}

@Composable
private fun Labels(title: String, secondary: String?, marquee: Boolean = false) {
    val colors = ExtColors.current
    Column {
        Text(
            title,
            if (marquee) Modifier.basicMarquee() else Modifier,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = text(15, 20, FontWeight.Medium),
        )
        if (!secondary.isNullOrEmpty()) {
            Text(
                secondary,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = text(12, 17, FontWeight.Normal),
            )
        }
    }
}

@Composable
private fun Slider(
    slider: SliderUi,
    label: Int,
    icon: @Composable (tint: Color, progress: () -> Float) -> Unit,
) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    InteractiveVerticalSlider(
        value = slider.value,
        label = stringResource(label),
        onChange = slider.onChange,
        onFinished = slider.onFinished,
        onBlocked = slider.onBlocked,
        steps = slider.steps,
        onLongPress =
            slider.onLongPress?.let { onLongPress ->
                {
                    coordinates
                        ?.takeIf { it.isAttached }
                        ?.let {
                            onLongPress(Rect(it.positionOnScreen(), it.size.toSize()), slider.value)
                        }
                }
            },
        modifier =
            Modifier.width(ControlCenterDimens.SliderWidth)
                .fillMaxHeight()
                .onGloballyPositioned { coordinates = it },
    ) { tint, _, progress ->
        icon(tint, progress)
    }
}

@Composable
internal fun VolumeIcon(
    tint: Color,
    muted: Boolean,
    onPods: Boolean = false,
    size: Dp = ControlCenterDimens.TileIcon,
) {
    Icon(
        painterResource(
            when {
                onPods -> R.drawable.ic_ext_pods
                muted -> R.drawable.ic_ext_vol_mute
                else -> R.drawable.ic_ext_vol
            }
        ),
        contentDescription = null,
        Modifier.size(size),
        tint = tint,
    )
}

@Composable
private fun DevicesCard(
    connected: Int,
    activeDeviceName: String?,
    onPods: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val bubbleColor by
        animateColorAsState(
            if (connected > 0) colors.accent else colors.iconOff,
            ExtMotion.fade(),
            label = "devices_bubble",
        )
    val subtitle =
        when {
            !activeDeviceName.isNullOrBlank() && connected > 1 ->
                stringResource(R.string.ext_cc_devices_active_multi, activeDeviceName, connected)
            !activeDeviceName.isNullOrBlank() -> activeDeviceName
            connected > 0 -> stringResource(R.string.ext_cc_devices_connected, connected)
            else -> stringResource(R.string.ext_cc_devices_none)
        }
    Row(
        modifier
            .extPressScale()
            .clip(CARD_SHAPE)
            .background(colors.glass)
            .clickable(role = Role.Button) {
                ExtHaptics.click(view)
                onClick()
            }
            .padding(start = 10.dp, end = 12.dp),
        horizontalArrangement = spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(BUBBLE).clip(CircleShape).background(bubbleColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (onPods) R.drawable.ic_ext_pods else R.drawable.ic_ext_devices),
                contentDescription = null,
                Modifier.size(ControlCenterDimens.TileIcon),
                tint = Color.White,
            )
        }
        Labels(stringResource(R.string.ext_cc_devices), subtitle)
    }
}

@Composable
private fun RingerCard(current: Ringer, onSelect: (Ringer) -> Unit, modifier: Modifier) {
    val colors = ExtColors.current
    val view = LocalView.current
    Row(
        modifier
            .blockTaps()
            .clip(CARD_SHAPE)
            .background(colors.glass)
            .padding(horizontal = 10.dp)
            .selectableGroup(),
        horizontalArrangement = SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ringer.entries.forEach { mode ->
            val selected = mode == current
            val background by
                animateColorAsState(
                    if (selected) colors.accent else colors.accent.copy(alpha = 0f),
                    ExtMotion.fade(),
                    label = "ringer",
                )
            Box(
                Modifier.extPressScale()
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(background)
                    .selectable(selected, role = Role.RadioButton) {
                        if (!selected) ExtHaptics.segment(view)
                        onSelect(mode)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(mode.icon),
                    stringResource(mode.label),
                    Modifier.size(SMALL_ICON),
                    tint = if (selected) Color.White else colors.text,
                )
            }
        }
    }
}

@Composable
private fun MediaCard(media: ExtMedia?, listening: () -> Boolean, modifier: Modifier) {
    val colors = ExtColors.current
    val view = LocalView.current
    Column(
        modifier
            .blockTaps()
            .clip(RoundedCornerShape(32.dp))
            .background(colors.glass)
            .then(
                media?.onOpen?.let { open ->
                    Modifier.clickable {
                        ExtHaptics.click(view)
                        open()
                    }
                } ?: Modifier
            )
            .padding(14.dp)
    ) {
        Row(
            horizontalArrangement = spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val shape = RoundedCornerShape(14.dp)
            if (media?.artwork != null) {
                Image(
                    media.artwork,
                    contentDescription = null,
                    Modifier.size(COVER).clip(shape),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(
                    Modifier.size(COVER).clip(shape).background(colors.iconOff),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_ext_note),
                        contentDescription = null,
                        Modifier.size(SMALL_ICON),
                        tint = Color.White,
                    )
                }
            }
            // 歌名常常放不下，滚动几次显示完整
            Labels(
                media?.title ?: stringResource(R.string.ext_cc_no_media),
                media?.subtitle,
                marquee = true,
            )
        }
        Spacer(Modifier.height(14.dp))
        Progress(media, listening)
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = SpaceBetween) {
            MediaButton(R.drawable.ic_ext_prev, R.string.ext_cc_previous, media?.onPrevious)
            MediaButton(
                if (media?.isPlaying == true) R.drawable.ic_ext_pause else R.drawable.ic_ext_play,
                if (media?.isPlaying == true) R.string.ext_cc_pause else R.string.ext_cc_play,
                media?.onPlayPause,
            )
            MediaButton(R.drawable.ic_ext_next, R.string.ext_cc_next, media?.onNext)
        }
    }
}

@Composable
private fun Progress(media: ExtMedia?, listening: () -> Boolean) {
    val colors = ExtColors.current
    var fraction by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(media) {
        if (media == null) {
            fraction = 0f
            return@LaunchedEffect
        }
        snapshotFlow { listening() }
            .collectLatest { visible ->
                while (visible) {
                    val playback = media.playback()
                    fraction =
                        if (playback != null && playback.durationMs > 0) {
                            playback.positionMs.toFloat() / playback.durationMs
                        } else {
                            0f
                        }
                    if (!media.isPlaying) break
                    delay(PROGRESS_INTERVAL_MS)
                }
            }
    }
    Spacer(
        Modifier.padding(horizontal = 2.dp).fillMaxWidth().height(4.dp).drawBehind {
            val radius = CornerRadius(size.height / 2)
            drawRoundRect(colors.glassFill, cornerRadius = radius)
            val width = size.width * fraction.coerceIn(0f, 1f)
            val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
            drawRoundRect(colors.accent, Offset(left, 0f), Size(width, size.height), radius)
        }
    )
}

@Composable
private fun MediaButton(icon: Int, label: Int, onClick: (() -> Unit)?) {
    val view = LocalView.current
    Box(
        Modifier.extPressScale(onClick != null)
            .size(44.dp)
            .clip(CircleShape)
            .clickable(enabled = onClick != null, role = Role.Button) {
                ExtHaptics.click(view)
                onClick?.invoke()
            }
            .alpha(if (onClick != null) 1f else DISABLED_ALPHA),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon),
            stringResource(label),
            Modifier.size(24.dp),
            tint = ExtColors.current.text,
        )
    }
}

private fun text(size: Int, lineHeight: Int, weight: FontWeight) =
    TextStyle(fontSize = size.sp, lineHeight = lineHeight.sp, fontWeight = weight)

private const val PRIMARY_COUNT = 2
/** 标题、大磁贴、媒体和滑块、设备和响铃。 */
private const val FIXED_ROWS = 4
private const val ROW_DELAY = 0.06f
private const val MAX_TOTAL_DELAY = 0.5f
private const val DISABLED_ALPHA = 0.4f
private const val PROGRESS_INTERVAL_MS = 1_000L
private val CARD_SHAPE = RoundedCornerShape(36.dp)
private val BUBBLE = 52.dp
private val COVER = 48.dp
private val SMALL_ICON = 27.dp
private val HEADER_BUTTON = 40.dp
private val HEADER_ICON = 21.dp
