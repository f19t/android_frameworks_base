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

package com.android.systemui.ext.lockscreen

import android.content.Context
import android.content.res.Configuration
import android.util.TypedValue
import kotlin.math.roundToInt

/** 锁屏的位置和尺寸，单位是像素。数值来自主仓库 docs/视觉规范.md 的“锁屏”。 */
internal class LockscreenMetrics(private val context: Context) {
    private val resources = context.resources
    private val landscape =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** 字号最多放大到 1.3 倍，再大会挤到通知。 */
    val dateTextSize: Float
        get() {
            val scale = resources.configuration.fontScale.coerceAtMost(MAX_FONT_SCALE)
            return DATE_TEXT * scale * resources.displayMetrics.density
        }

    val dateTop: Int
        get() = dp(if (landscape) 28f else 76f)

    val dateHeight: Int
        get() = (dateTextSize * DATE_LINE / DATE_TEXT).roundToInt()

    val clockTop: Int
        get() = dateTop + dateHeight + dp(if (landscape) 4f else 12f)

    /** 包含上下留白的高度，见 [StrokeDigits.BOX]。 */
    fun clockHeight(large: Boolean): Int =
        dp(if (landscape) 56f else if (large) CLOCK_LARGE else CLOCK_SMALL)

    val notificationTop: Int
        get() = clockTop + clockHeight(large = false) + dp(if (landscape) 16f else 34f)

    val buttonSize = dp(48f)
    val buttonSide = dp(24f)
    val buttonBottom = dp(40f)

    fun dp(value: Float): Int =
        TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                resources.displayMetrics,
            )
            .roundToInt()

    private companion object {
        const val DATE_TEXT = 17f
        const val DATE_LINE = 24f
        const val MAX_FONT_SCALE = 1.3f
        const val CLOCK_LARGE = 98f
        const val CLOCK_SMALL = 76f
    }
}
