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

package com.android.systemui.ext.island

import android.graphics.drawable.Drawable
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import com.android.systemui.ext.media.ExtPlayback
import com.android.systemui.ext.pods.PodsBattery
import com.android.systemui.ext.pods.PodsMode
import com.android.systemui.ext.pods.PodsPart

/** 岛上的一个活动。只包含界面需要的数据，不依赖具体来源。 */
@Immutable
data class IslandItem(
    /** 同一个活动更新内容时保持不变。 */
    val key: String,
    val kind: IslandKind,
    val icon: IslandIcon,
    /** 收起时右侧的内容。没有时只显示图标。 */
    val trailing: IslandText? = null,
    val title: String,
    val subtitle: String? = null,
    /** 0 到 1，没有进度时为 null。 */
    val progress: Float? = null,
    /** 分段进度每一段的长度，只看比例。只有一段时为空。 */
    val progressSegments: List<Int> = emptyList(),
    /** 卡片右侧的重点数字，默认与 [trailing] 相同。 */
    val emphasis: IslandText? = trailing,
    val actions: List<IslandAction> = emptyList(),
    val media: IslandMedia? = null,
    val pods: IslandPods? = null,
    /** 点击卡片时打开对应的应用。 */
    val onOpen: (() -> Unit)? = null,
    /** 长按卡片时以小窗打开对应的应用（仅 ext_freeform 开启时生效）。 */
    val onOpenFreeform: (() -> Unit)? = null,
    /** 可选覆盖收起态和重点数字配色（用于万能上岛分类区分）。 */
    val tintOverride: Color? = null,
    /** 可选覆盖收起态图标的颜色，文字不变。 */
    val iconTint: Color? = null,
    /** 可选覆盖展开态图标徽章底色。 */
    val badgeOverride: Color? = null,
) {
    val accentTint: Color
        get() = tintOverride ?: kind.tint

    val badgeColor: Color
        get() = badgeOverride ?: kind.badge
}

/** 顺序就是显示的先后，靠前的占据主要位置。 */
enum class IslandKind(
    /** 收起时图标和文字的颜色。 */
    val tint: Color,
    /** 卡片图标的底色。 */
    val badge: Color,
) {
    Charging(IslandColors.Green, IslandColors.BadgeGreen),
    Headset(IslandColors.Text, IslandColors.BadgeSlate),
    Call(IslandColors.Green, IslandColors.BadgeGreen),
    Record(IslandColors.Red, IslandColors.BadgeRed),
    Cast(IslandColors.Blue, IslandColors.BadgeSlate),
    Live(IslandColors.Text, IslandColors.BadgeGray),
    Media(IslandColors.Orange, IslandColors.BadgeOrange),
    Torch(IslandColors.Blue, IslandColors.BadgeGray),
}

sealed interface IslandIcon {
    /** 自己画的单色图标，按类型着色。 */
    data class Symbol(@DrawableRes val res: Int) : IslandIcon

    /** 应用图标，保留原色。 */
    data class App(val drawable: Drawable) : IslandIcon
}

sealed interface IslandText {
    data class Plain(val text: String) : IslandText

    /** 计时，[zeroElapsedMs] 是计时起点或终点，按 SystemClock.elapsedRealtime 计。 */
    data class Clock(val zeroElapsedMs: Long, val countDown: Boolean) : IslandText

    /** 距离某个时刻还有几分钟，按系统时间计。 */
    data class Until(val timeMs: Long) : IslandText
}

@Immutable
data class IslandAction(val label: String, val style: Style = Style.Normal, val onClick: () -> Unit) {
    enum class Style {
        Normal,
        Accept,
        Reject,
    }
}

/** AirPods 的电量和聆听模式。 */
@Immutable
data class IslandPods(
    /** 收起时右侧电量环显示的电量。为 null 时按普通活动显示图标和 [IslandItem.trailing]。 */
    val pill: PodsBattery?,
    /** 没有的部件表示耳机还没报告。 */
    val batteries: Map<PodsPart, PodsBattery>,
    /** 耳机处于“关闭”时为 null，几个模式都不选中。 */
    val mode: PodsMode?,
    /** 不能切换时为 null。 */
    val onSelectMode: ((PodsMode) -> Unit)?,
)

@Immutable
data class IslandMedia(
    val artwork: ImageBitmap?,
    val isPlaying: Boolean,
    /** 正在用耳机等外接设备播放。 */
    val onExternalDevice: Boolean,
    val onPrevious: (() -> Unit)?,
    val onPlayPause: (() -> Unit)?,
    val onNext: (() -> Unit)?,
    val playback: suspend () -> ExtPlayback?,
)

/** 灵动岛不分深浅色，始终是黑底。数值来自主仓库 docs/视觉规范.md。 */
object IslandColors {
    val Surface = Color(0xFF000000)
    val Text = Color(0xFFF1F2F5)
    val TextSecondary = Color(0xFFA2A8B3)
    val Button = Color(0xFF2A2D33)
    val ButtonPressed = Color(0xFF3A3E46)
    /** 选择条的底色，和其中选中的一格。 */
    val Segments = Color(0xFF17191C)
    val SegmentSelected = Color(0xFF33373E)
    val Accept = Color(0xFF1C7D46)
    val Reject = Color(0xFFD23A31)
    val Green = Color(0xFF5FD08A)
    val Orange = Color(0xFFFFB066)
    val Red = Color(0xFFFF8C83)
    val Blue = Color(0xFF86B1FF)

    val BadgeGreen = Color(0xFF1C7D46)
    val BadgeOrange = Color(0xFFB4540A)
    val BadgeRed = Color(0xFFD23A31)
    val BadgeTeal = Color(0xFF0F7F8C)
    val BadgeBlue = Color(0xFF1761E0)
    val BadgeSlate = Color(0xFF2C6FA8)
    val BadgeGray = Color(0xFF5B626E)
}
