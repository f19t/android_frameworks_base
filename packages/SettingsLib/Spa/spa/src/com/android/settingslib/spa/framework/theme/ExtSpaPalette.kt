package com.android.settingslib.spa.framework.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * 固定蓝主色的 Spa Compose 配色表，数值严格对齐 docs/视觉规范.md，不随壁纸动态变化。
 */
internal fun extSpaLightColorScheme(): ColorScheme = lightColorScheme(
    primary = Color(0xFF1761E0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE8F0FE),
    onPrimaryContainer = Color(0xFF1761E0),
    secondary = Color(0xFF626872),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE9EBF0),
    onSecondaryContainer = Color(0xFF15171B),
    background = Color(0xFFF2F3F6),
    onBackground = Color(0xFF15171B),
    surface = Color(0xFFF2F3F6),
    onSurface = Color(0xFF15171B),
    surfaceVariant = Color(0xFFE9EBF0),
    onSurfaceVariant = Color(0xFF626872),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFE7E9EF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F8FA),
    surfaceContainer = Color(0xFFF2F3F6),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFE9EBF0),
    outline = Color(0xFFC3C8D1),
    outlineVariant = Color(0x1415171B), // rgba(21, 23, 27, 0.08) 卡片内缩细分隔线
    error = Color(0xFFD02B22),
    onError = Color(0xFFFFFFFF),
)

internal fun extSpaDarkColorScheme(): ColorScheme = darkColorScheme(
    primary = Color(0xFF2C6FE8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF162238),
    onPrimaryContainer = Color(0xFF86B1FF),
    secondary = Color(0xFFA2A8B3),
    onSecondary = Color(0xFF0A0B0D),
    secondaryContainer = Color(0xFF34383F),
    onSecondaryContainer = Color(0xFFF1F2F5),
    background = Color(0xFF0A0B0D),
    onBackground = Color(0xFFF1F2F5),
    surface = Color(0xFF0A0B0D),
    onSurface = Color(0xFFF1F2F5),
    surfaceVariant = Color(0xFF2A2E35),
    onSurfaceVariant = Color(0xFFA2A8B3),
    surfaceBright = Color(0xFF1A1C20),
    surfaceDim = Color(0xFF0A0B0D),
    surfaceContainerLowest = Color(0xFF0A0B0D),
    surfaceContainerLow = Color(0xFF14161A),
    surfaceContainer = Color(0xFF0A0B0D),
    surfaceContainerHigh = Color(0xFF24272C),
    surfaceContainerHighest = Color(0xFF34383F),
    outline = Color(0xFF4B505A),
    outlineVariant = Color(0x1AFFFFFF), // rgba(255, 255, 255, 0.10) 卡片内缩细分隔线
    error = Color(0xFFD23A31),
    onError = Color(0xFFFFFFFF),
)
