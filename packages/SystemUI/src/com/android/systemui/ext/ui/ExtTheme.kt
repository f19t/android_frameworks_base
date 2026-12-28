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

package com.android.systemui.ext.ui

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput

/**
 * 自研界面共用的颜色。数值来自主仓库 docs/视觉规范.md，改颜色时先改那份文档。
 *
 * 主色固定为蓝色，不跟随壁纸，所以不从 MaterialTheme 取。
 */
@Immutable
data class ExtColors(
    val text: Color,
    val textSecondary: Color,
    val accent: Color,
    val accentPressed: Color,
    val accentText: Color,
    val sheet: Color,
    val fill: Color,
    val fillPressed: Color,
    /** 半透明卡片，盖在模糊的背景上。 */
    val glass: Color,
    val glassPressed: Color,
    /** 半透明卡片里的按钮和进度条底色。 */
    val glassFill: Color,
    /** 未开启的图标圆底。 */
    val iconOff: Color,
    /** 控制中心和通知面板盖在模糊壁纸上的底色。 */
    val panel: Color,
    val outline: Color,
) {
    companion object {
        val Light =
            ExtColors(
                text = Color(0xFF15171B),
                textSecondary = Color(0xFF626872),
                accent = Color(0xFF1761E0),
                accentPressed = Color(0xFF124DB4),
                accentText = Color(0xFF1761E0),
                sheet = Color(0xFFFFFFFF),
                fill = Color(0xFFE9EBF0),
                fillPressed = Color(0xFFD9DCE4),
                glass = Color(0xC7FFFFFF),
                glassPressed = Color(0xF2FFFFFF),
                glassFill = Color(0x1415171B),
                iconOff = Color(0xFF6E7580),
                panel = Color(0x94ECEFF5),
                outline = Color(0x1415171B),
            )

        val Dark =
            ExtColors(
                text = Color(0xFFF1F2F5),
                textSecondary = Color(0xFFA2A8B3),
                accent = Color(0xFF2C6FE8),
                accentPressed = Color(0xFF2259BD),
                accentText = Color(0xFF86B1FF),
                sheet = Color(0xFF24272C),
                fill = Color(0xFF34383F),
                fillPressed = Color(0xFF434851),
                glass = Color(0xCC2C3038),
                glassPressed = Color(0xE6434851),
                glassFill = Color(0x1AFFFFFF),
                iconOff = Color(0xFF4B505A),
                panel = Color(0x8F08090C),
                outline = Color(0x29FFFFFF),
            )

        val current: ExtColors
            @Composable @ReadOnlyComposable get() = if (isSystemInDarkTheme()) Dark else Light
    }
}

/** 视觉规范里的四种弹簧，新写的动画只从这里选。 */
object ExtMotion {
    /** 展开：打开面板、弹窗。 */
    fun <T> open(): SpringSpec<T> = spring(dampingRatio = 0.80f, stiffness = 204f)

    /** 收起：关闭、松手归位。 */
    fun <T> close(): SpringSpec<T> = spring(dampingRatio = 0.90f, stiffness = 305f)

    /** 小控件：开关滑块、按压后松开。 */
    fun <T> control(): SpringSpec<T> = spring(dampingRatio = 0.75f, stiffness = 632f)

    /** 淡变：透明度、颜色。 */
    fun <T> fade(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 632f)
}

/** 按下时缩小到 96%。只观察手势，不消费，点击由调用处自己处理。 */
fun Modifier.extPressScale(enabled: Boolean = true): Modifier =
    if (!enabled) this
    else
        composed {
            var pressed by remember { mutableStateOf(false) }
            val scale by
                animateFloatAsState(
                    targetValue = if (pressed) 0.96f else 1f,
                    animationSpec = if (pressed) ExtMotion.fade() else ExtMotion.control(),
                    label = "press",
                )
            pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            pressed = false
                        }
                    }
                }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
        }
