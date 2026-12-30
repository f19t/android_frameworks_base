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
                primaryContainer = Color(0xFF162238),
                onPrimaryContainer = Color(0xFF86B1FF),
                inversePrimary = Color(0xFF1761E0),
                secondary = Color(0xFFA2A8B3),
                onSecondary = Color(0xFF0A0B0D),
                secondaryContainer = Color(0xFF34383F),
                onSecondaryContainer = Color(0xFFF1F2F5),
                tertiary = Color(0xFF86B1FF),
                onTertiary = Color(0xFF0A0B0D),
                tertiaryContainer = Color(0xFF162238),
                onTertiaryContainer = Color(0xFF86B1FF),
                background = Color(0xFF0A0B0D),
                onBackground = Color(0xFFF1F2F5),
                surface = Color(0xFF0A0B0D),
                onSurface = Color(0xFFF1F2F5),
                surfaceVariant = Color(0xFF34383F),
                onSurfaceVariant = Color(0xFFA2A8B3),
                surfaceTint = Color(0xFF2C6FE8),
                inverseSurface = Color(0xFFF1F2F5),
                inverseOnSurface = Color(0xFF15171B),
                error = Color(0xFFD23A31),
                onError = Color.White,
                errorContainer = Color(0xFF3D1B19),
                onErrorContainer = Color(0xFFFF8C83),
                outline = Color(0xFF4B505A),
                outlineVariant = Color(0x29FFFFFF),
                scrim = Color(0x99000000),
                surfaceBright = Color(0xFF24272C),
                surfaceDim = Color(0xFF0A0B0D),
                surfaceContainerLowest = Color(0xFF0A0B0D),
                surfaceContainerLow = Color(0xFF141619),
                surfaceContainer = Color(0xFF1A1C20),
                surfaceContainerHigh = Color(0xFF24272C),
                surfaceContainerHighest = Color(0xFF34383F),
                primaryFixed = PRIMARY_FIXED,
                primaryFixedDim = PRIMARY_FIXED_DIM,
                onPrimaryFixed = ON_PRIMARY_FIXED,
                onPrimaryFixedVariant = ON_PRIMARY_FIXED_VARIANT,
                secondaryFixed = SECONDARY_FIXED,
                secondaryFixedDim = SECONDARY_FIXED_DIM,
                onSecondaryFixed = ON_SECONDARY_FIXED,
                onSecondaryFixedVariant = ON_SECONDARY_FIXED_VARIANT,
                tertiaryFixed = TERTIARY_FIXED,
                tertiaryFixedDim = TERTIARY_FIXED_DIM,
                onTertiaryFixed = ON_TERTIARY_FIXED,
                onTertiaryFixedVariant = ON_TERTIARY_FIXED_VARIANT,
            )
        } else {
            base.copy(
                primary = Color(0xFF1761E0),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE8F0FE),
                onPrimaryContainer = Color(0xFF1761E0),
                inversePrimary = Color(0xFF86B1FF),
                secondary = Color(0xFF626872),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFE9EBF0),
                onSecondaryContainer = Color(0xFF15171B),
                tertiary = Color(0xFF1761E0),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFE8F0FE),
                onTertiaryContainer = Color(0xFF1761E0),
                background = Color(0xFFF2F3F6),
                onBackground = Color(0xFF15171B),
                surface = Color(0xFFF2F3F6),
                onSurface = Color(0xFF15171B),
                surfaceVariant = Color(0xFFE9EBF0),
                onSurfaceVariant = Color(0xFF626872),
                surfaceTint = Color(0xFF1761E0),
                inverseSurface = Color(0xFF1A1C20),
                inverseOnSurface = Color(0xFFF1F2F5),
                error = Color(0xFFD02B22),
                onError = Color.White,
                errorContainer = Color(0xFFFCE8E6),
                onErrorContainer = Color(0xFFC9271E),
                outline = Color(0xFFC3C8D1),
                outlineVariant = Color(0x1415171B),
                scrim = Color(0x6B0A0C12),
                surfaceBright = Color(0xFFFFFFFF),
                surfaceDim = Color(0xFFE9EBF0),
                surfaceContainerLowest = Color(0xFFFFFFFF),
                surfaceContainerLow = Color(0xFFF8F9FB),
                surfaceContainer = Color(0xFFFFFFFF),
                surfaceContainerHigh = Color(0xFFFFFFFF),
                surfaceContainerHighest = Color(0xFFE9EBF0),
                primaryFixed = PRIMARY_FIXED,
                primaryFixedDim = PRIMARY_FIXED_DIM,
                onPrimaryFixed = ON_PRIMARY_FIXED,
                onPrimaryFixedVariant = ON_PRIMARY_FIXED_VARIANT,
                secondaryFixed = SECONDARY_FIXED,
                secondaryFixedDim = SECONDARY_FIXED_DIM,
                onSecondaryFixed = ON_SECONDARY_FIXED,
                onSecondaryFixedVariant = ON_SECONDARY_FIXED_VARIANT,
                tertiaryFixed = TERTIARY_FIXED,
                tertiaryFixedDim = TERTIARY_FIXED_DIM,
                onTertiaryFixed = ON_TERTIARY_FIXED,
                onTertiaryFixedVariant = ON_TERTIARY_FIXED_VARIANT,
            )
        }
    }

    private val PRIMARY_FIXED = Color(0xFFE8F0FE)
    private val PRIMARY_FIXED_DIM = Color(0xFF86B1FF)
    private val ON_PRIMARY_FIXED = Color(0xFF15171B)
    private val ON_PRIMARY_FIXED_VARIANT = Color(0xFF1761E0)
    private val SECONDARY_FIXED = Color(0xFFE9EBF0)
    private val SECONDARY_FIXED_DIM = Color(0xFFD9DCE4)
    private val ON_SECONDARY_FIXED = Color(0xFF15171B)
    private val ON_SECONDARY_FIXED_VARIANT = Color(0xFF626872)
    private val TERTIARY_FIXED = Color(0xFFE8F0FE)
    private val TERTIARY_FIXED_DIM = Color(0xFF86B1FF)
    private val ON_TERTIARY_FIXED = Color(0xFF15171B)
    private val ON_TERTIARY_FIXED_VARIANT = Color(0xFF1761E0)
}
