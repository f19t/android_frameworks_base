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

package com.android.compose.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * SystemUI Compose 主题与弹窗配色覆盖，数值来自主仓库 docs/视觉规范.md。
 *
 * PlatformComposeCore 先于 SystemUI 编译，不能反向依赖 com.android.systemui.ext.*，
 * 因此状态由 SystemUI 侧的 SystemUiThemeStartable 注入。
 */
object ExtPlatformColors {
    var enabled by mutableStateOf(false)

    fun apply(base: ColorScheme, isDarkTheme: Boolean): ColorScheme {
        if (!enabled) return base
        return if (isDarkTheme) {
            base.copy(
                primary = Color(0xFF2C6FE8),
                onPrimary = Color.White,
                primaryContainer = Color(0xFF34383F),
                onPrimaryContainer = Color(0xFF86B1FF),
                secondary = Color(0xFFA2A8B3),
                secondaryContainer = Color(0xFF34383F),
                onSecondaryContainer = Color(0xFFF1F2F5),
                surface = Color(0xFF0A0B0D),
                surfaceContainerLowest = Color(0xFF0A0B0D),
                surfaceContainerLow = Color(0xFF141619),
                surfaceContainer = Color(0xFF1A1C20),
                surfaceContainerHigh = Color(0xFF24272C),
                surfaceContainerHighest = Color(0xFF34383F),
                onSurface = Color(0xFFF1F2F5),
                onSurfaceVariant = Color(0xFFA2A8B3),
                outline = Color(0xFF4B505A),
                outlineVariant = Color(0x29FFFFFF),
                error = Color(0xFFD23A31),
                onError = Color.White,
            )
        } else {
            base.copy(
                primary = Color(0xFF1761E0),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE9EBF0),
                onPrimaryContainer = Color(0xFF1761E0),
                secondary = Color(0xFF626872),
                secondaryContainer = Color(0xFFE9EBF0),
                onSecondaryContainer = Color(0xFF15171B),
                surface = Color(0xFFF2F3F6),
                surfaceContainerLowest = Color(0xFFFFFFFF),
                surfaceContainerLow = Color(0xFFF8F9FB),
                surfaceContainer = Color(0xFFFFFFFF),
                surfaceContainerHigh = Color(0xFFFFFFFF),
                surfaceContainerHighest = Color(0xFFE9EBF0),
                onSurface = Color(0xFF15171B),
                onSurfaceVariant = Color(0xFF626872),
                outline = Color(0xFFC3C8D1),
                outlineVariant = Color(0x1415171B),
                error = Color(0xFFD02B22),
                onError = Color.White,
            )
        }
    }
}
