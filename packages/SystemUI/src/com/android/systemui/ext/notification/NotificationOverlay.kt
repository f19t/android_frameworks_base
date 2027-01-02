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

package com.android.systemui.ext.notification

import android.content.om.FabricatedOverlay
import android.content.om.OverlayIdentifier
import android.util.TypedValue

/** 替换通知圆角和间距的运行时资源覆盖层。 */
internal object NotificationOverlay {
    fun create(): FabricatedOverlay {
        val overlay = FabricatedOverlay.Builder(PACKAGE, NAME, PACKAGE).build()
        DIMENS.forEach { (name, dp) ->
            // Builder 只接受整数和颜色，尺寸要用这个方法
            overlay.setResourceValue(
                "$PACKAGE:dimen/$name",
                dp,
                TypedValue.COMPLEX_UNIT_DIP,
                /* configuration= */ null,
            )
        }
        return overlay
    }

    /** 以前的版本注册的覆盖层，数值已经过时，要注销，否则会一直生效。 */
    fun isOutdated(overlay: OverlayIdentifier): Boolean {
        val name = overlay.overlayName ?: return false
        return overlay.packageName == PACKAGE && name.startsWith(NAME_PREFIX) && name != NAME
    }

    const val PACKAGE = "com.android.systemui"
    private const val NAME_PREFIX = "ext_notification_style_"
    /** 覆盖层注册后会一直保留。修改 [DIMENS] 时把末尾的数字加一，旧的会自动注销。 */
    private const val NAME = NAME_PREFIX + "3"
    private val DIMENS =
        mapOf(
            "notification_corner_radius" to NotificationStyle.CARD_RADIUS_DP,
            // 相邻通知挨着的一侧，系统用很小的圆角连成一片，这里每张卡片都是完整的圆角
            "notification_corner_radius_small" to NotificationStyle.CARD_RADIUS_DP,
            "notification_divider_height" to 8f,
            // 不同分组之间系统会在上面的 8dp 之外再加一段，这里统一成一种间距
            "notification_section_divider_height" to 0f,
            "notification_section_divider_height_lockscreen" to 0f,
            "grouping_disabled_section_gap_height" to 0f,
            // 设备控制的弹出菜单引用了上面两个圆角，保持原来的大小
            "control_popup_corner_radius" to 28f,
            "control_popup_item_corner_radius" to 4f,
        )
}
