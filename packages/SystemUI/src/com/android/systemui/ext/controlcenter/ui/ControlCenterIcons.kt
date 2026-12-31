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

import android.content.res.Resources
import com.android.systemui.res.R

/**
 * 把系统内置磁贴映射为统一 1.8dp 圆角线条图标（对齐主仓库 docs/效果图/控制中心.html）。
 *
 * 返回 null 时自动回退到系统原图标，保证第三方 custom(...) 磁贴和未收录磁贴不丢失图标。
 */
internal fun tileIconRes(spec: String): Int? =
    when (spec) {
        "internet", "wifi" -> R.drawable.ic_ext_wifi
        "bt" -> R.drawable.ic_ext_bt
        "cell" -> R.drawable.ic_ext_tile_cell
        "flashlight" -> R.drawable.ic_ext_torch
        "rotation" -> R.drawable.ic_ext_tile_rotate
        "dnd", "modes_dnd" -> R.drawable.ic_ext_tile_dnd
        "airplane" -> R.drawable.ic_ext_tile_airplane
        "hotspot" -> R.drawable.ic_ext_tile_hotspot
        "dark" -> R.drawable.ic_ext_tile_dark
        "inversion" -> R.drawable.ic_ext_tile_invert
        "color_correction" -> R.drawable.ic_ext_tile_color
        "battery", "powershare", "reverse" -> R.drawable.ic_ext_tile_battery
        "saver", "datasaver" -> R.drawable.ic_ext_tile_data_saver
        "night" -> R.drawable.ic_ext_tile_night
        "reading_mode" -> R.drawable.ic_ext_tile_read
        "screenrecord" -> R.drawable.ic_ext_record
        "location" -> R.drawable.ic_ext_tile_location
        "alarm" -> R.drawable.ic_ext_alarm
        "cast" -> R.drawable.ic_ext_tile_cast
        "nfc" -> R.drawable.ic_ext_tile_nfc
        "qr_code_scanner" -> R.drawable.ic_ext_tile_qr
        "mictoggle" -> R.drawable.ic_ext_tile_mic
        "cameratoggle" -> R.drawable.ic_ext_tile_camera
        "controls" -> R.drawable.ic_ext_tile_controls
        "wallet" -> R.drawable.ic_ext_tile_wallet
        "aod" -> R.drawable.ic_ext_tile_aod
        "ambient_display" -> R.drawable.ic_ext_tile_ambient
        "caffeine" -> R.drawable.ic_ext_tile_caffeine
        "heads_up" -> R.drawable.ic_ext_tile_heads_up
        "vpn" -> R.drawable.ic_ext_tile_vpn
        "sync" -> R.drawable.ic_ext_tile_sync
        "usb_tether" -> R.drawable.ic_ext_tile_usb
        "reduce_brightness" -> R.drawable.ic_ext_tile_dim
        "onehanded" -> R.drawable.ic_ext_tile_onehand
        else -> null
    }

/** 系统把勿扰磁贴叫“模式”，看不出用途，没有模式开启时改叫“勿扰”；有模式开启时仍显示它的名字。 */
internal fun tileLabel(spec: String, label: String, resources: Resources): String =
    if (spec == "dnd" && label == resources.getString(R.string.quick_settings_modes_label)) {
        resources.getString(R.string.ext_cc_dnd)
    } else {
        label
    }
