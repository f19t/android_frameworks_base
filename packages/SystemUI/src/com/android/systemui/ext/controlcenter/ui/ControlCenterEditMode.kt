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

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.systemui.common.ui.compose.Icon as SysUiIcon
import com.android.systemui.common.ui.compose.load
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.qs.panels.ui.viewmodel.AvailableEditActions
import com.android.systemui.qs.panels.ui.viewmodel.EditModeViewModel
import com.android.systemui.qs.panels.ui.viewmodel.EditTileViewModel
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.res.R

/**
 * 全屏 ColorOS 风格磁贴编辑页，直接复用系统 [EditModeViewModel] 的持久化与可用性过滤。
 *
 * 点击红色 − 移除，点击蓝色 + 添加，点击已添加磁贴选中后通过前移/后移按钮精确排序。
 */
@Composable
fun ControlCenterEditMode(
    viewModel: EditModeViewModel,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ExtColors.current
    val view = LocalView.current
    val tiles by viewModel.tiles.collectAsStateWithLifecycle(emptyList())
    val currentTiles = remember(tiles) { tiles.filter { it.isCurrent } }
    val availableTiles = remember(tiles) { tiles.filterNot { it.isCurrent } }
    val primarySpecs =
        remember(currentTiles) {
            splitTiles(currentTiles) { it.tileSpec.spec }.first.map { it.tileSpec }.toSet()
        }
    val groupedAvailable =
        remember(availableTiles) { availableTiles.groupBy { it.category }.entries.toList() }
    var selectedSpec by remember { mutableStateOf<TileSpec?>(null) }
    val selectedIndex = currentTiles.indexOfFirst { it.tileSpec == selectedSpec }

    BackHandler { viewModel.stopEditing() }
    DisposableEffect(Unit) { onDispose { viewModel.stopEditing() } }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = ControlCenterDimens.MaxWidth)
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.extPressScale()
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(colors.glass)
                        .clickable(role = Role.Button) {
                            ExtHaptics.click(view)
                            viewModel.stopEditing()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_ext_back),
                        contentDescription = stringResource(R.string.ext_cc_done),
                        modifier = Modifier.size(21.dp),
                        tint = colors.text,
                    )
                }
                Text(
                    stringResource(R.string.ext_cc_edit_tiles),
                    Modifier.weight(1f).padding(start = 4.dp),
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style =
                        TextStyle(
                            fontSize = 19.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                )
                Box(
                    Modifier.extPressScale()
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(colors.glass)
                        .clickable(role = Role.Button) {
                            ExtHaptics.click(view)
                            selectedSpec = null
                            onReset()
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.ext_cc_reset),
                        color = colors.text,
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    )
                }
                Box(
                    Modifier.extPressScale()
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(colors.accent)
                        .clickable(role = Role.Button) {
                            ExtHaptics.click(view)
                            viewModel.stopEditing()
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.ext_cc_done),
                        color = Color.White,
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    )
                }
            }

            if (selectedIndex in currentTiles.indices) {
                val selectedTile = currentTiles[selectedIndex]
                ReorderBar(
                    label = selectedTile.label.text,
                    canMovePrev = selectedIndex > 0,
                    canMoveNext = selectedIndex < currentTiles.lastIndex,
                    onMovePrev = {
                        val specs = currentTiles.map { it.tileSpec }.toMutableList()
                        val prev = specs[selectedIndex - 1]
                        specs[selectedIndex - 1] = specs[selectedIndex]
                        specs[selectedIndex] = prev
                        viewModel.setTiles(specs)
                        ExtHaptics.click(view)
                    },
                    onMoveNext = {
                        val specs = currentTiles.map { it.tileSpec }.toMutableList()
                        val next = specs[selectedIndex + 1]
                        specs[selectedIndex + 1] = specs[selectedIndex]
                        specs[selectedIndex] = next
                        viewModel.setTiles(specs)
                        ExtHaptics.click(view)
                    },
                    onConfirm = {
                        ExtHaptics.click(view)
                        selectedSpec = null
                    },
                )
            }

            Column(
                Modifier.weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 28.dp),
                verticalArrangement = spacedBy(14.dp),
            ) {
                EditSectionCard {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.ext_cc_added_tiles, currentTiles.size),
                            color = colors.textSecondary,
                            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            stringResource(R.string.ext_cc_edit_hint),
                            color = colors.textSecondary,
                            style = TextStyle(fontSize = 12.sp),
                        )
                    }
                    EditTileGrid(
                        tiles = currentTiles,
                        selectedSpec = selectedSpec,
                        primarySpecs = primarySpecs,
                        isCurrentSection = true,
                        onTileClick = { tile ->
                            ExtHaptics.click(view)
                            selectedSpec =
                                if (selectedSpec == tile.tileSpec) null else tile.tileSpec
                        },
                        onBadgeClick = { tile ->
                            if (AvailableEditActions.REMOVE in tile.availableEditActions) {
                                ExtHaptics.toggle(view, false)
                                if (selectedSpec == tile.tileSpec) selectedSpec = null
                                viewModel.removeTile(tile.tileSpec)
                            }
                        },
                    )
                }

                Text(
                    stringResource(R.string.ext_cc_available_tiles),
                    color = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 6.dp),
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                )

                if (groupedAvailable.isEmpty()) {
                    EditSectionCard {
                        SheetHint(stringResource(R.string.ext_cc_all_tiles_added))
                    }
                } else {
                    groupedAvailable.forEach { (category, items) ->
                        EditSectionCard {
                            val title = category.label.load() ?: category.name
                            Text(
                                title,
                                color = colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                            )
                            EditTileGrid(
                                tiles = items,
                                selectedSpec = null,
                                primarySpecs = emptySet(),
                                isCurrentSection = false,
                                onTileClick = { tile ->
                                    ExtHaptics.toggle(view, true)
                                    viewModel.addTile(tile.tileSpec)
                                },
                                onBadgeClick = { tile ->
                                    ExtHaptics.toggle(view, true)
                                    viewModel.addTile(tile.tileSpec)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditSectionCard(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(ExtColors.current.glass)
            .padding(horizontal = 10.dp, vertical = 14.dp),
        verticalArrangement = spacedBy(10.dp),
    ) {
        content()
    }
}

@Composable
private fun ReorderBar(
    label: String,
    canMovePrev: Boolean,
    canMoveNext: Boolean,
    onMovePrev: () -> Unit,
    onMoveNext: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = ExtColors.current
    Row(
        Modifier.fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(colors.sheet)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = spacedBy(6.dp),
    ) {
        Text(
            label,
            Modifier.weight(1f),
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
        )
        MiniActionChip(
            text = stringResource(R.string.ext_cc_move_prev),
            enabled = canMovePrev,
            primary = false,
            onClick = onMovePrev,
        )
        MiniActionChip(
            text = stringResource(R.string.ext_cc_move_next),
            enabled = canMoveNext,
            primary = false,
            onClick = onMoveNext,
        )
        MiniActionChip(
            text = stringResource(R.string.ext_cc_done),
            enabled = true,
            primary = true,
            onClick = onConfirm,
        )
    }
}

@Composable
private fun MiniActionChip(
    text: String,
    enabled: Boolean,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val colors = ExtColors.current
    Box(
        Modifier.alpha(if (enabled) 1f else 0.4f)
            .height(30.dp)
            .clip(CircleShape)
            .background(if (primary) colors.accent else colors.fill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (primary) Color.White else colors.text,
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
        )
    }
}

@Composable
private fun EditTileGrid(
    tiles: List<EditTileViewModel>,
    selectedSpec: TileSpec?,
    primarySpecs: Set<TileSpec>,
    isCurrentSection: Boolean,
    onTileClick: (EditTileViewModel) -> Unit,
    onBadgeClick: (EditTileViewModel) -> Unit,
) {
    val rows = tiles.chunked(ControlCenterDimens.Columns)
    Column(verticalArrangement = spacedBy(14.dp)) {
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = spacedBy(8.dp)) {
                row.forEach { tile ->
                    EditTileItem(
                        tile = tile,
                        selected = tile.tileSpec == selectedSpec,
                        isPrimary = tile.tileSpec in primarySpecs,
                        isCurrentSection = isCurrentSection,
                        onClick = { onTileClick(tile) },
                        onBadgeClick = { onBadgeClick(tile) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(ControlCenterDimens.Columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun EditTileItem(
    tile: EditTileViewModel,
    selected: Boolean,
    isPrimary: Boolean,
    isCurrentSection: Boolean,
    onClick: () -> Unit,
    onBadgeClick: () -> Unit,
    modifier: Modifier,
) {
    val colors = ExtColors.current
    val canRemove = AvailableEditActions.REMOVE in tile.availableEditActions
    val customIcon = remember(tile.tileSpec.spec) { tileIconRes(tile.tileSpec.spec) }

    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = spacedBy(5.dp),
    ) {
        Box(Modifier.size(58.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxSize()
                    .clip(CircleShape)
                    .background(colors.sheet)
                    .then(
                        if (selected) Modifier.border(2.5.dp, colors.accent, CircleShape)
                        else Modifier
                    )
                    .clickable(role = Role.Button, onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                if (customIcon != null) {
                    Icon(
                        painterResource(customIcon),
                        contentDescription = null,
                        modifier = Modifier.size(25.dp),
                        tint = colors.text,
                    )
                } else {
                    SysUiIcon(
                        icon = tile.icon,
                        modifier = Modifier.size(25.dp),
                        tint = colors.text,
                    )
                }
            }
            if (!isCurrentSection || canRemove) {
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .offset(x = 3.dp, y = (-3).dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (isCurrentSection) DANGER_RED else colors.accent)
                        .clickable(role = Role.Button, onClick = onBadgeClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (isCurrentSection) "−" else "+",
                        color = Color.White,
                        style =
                            TextStyle(
                                fontSize = 14.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                    )
                }
            }
            if (isPrimary) {
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .offset(y = 4.dp)
                        .clip(CircleShape)
                        .background(colors.accent)
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        stringResource(R.string.ext_cc_primary_tile),
                        color = Color.White,
                        style =
                            TextStyle(
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                    )
                }
            }
        }
        Text(
            tile.label.text,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
        )
    }
}

private val DANGER_RED = Color(0xFFD02B22)
