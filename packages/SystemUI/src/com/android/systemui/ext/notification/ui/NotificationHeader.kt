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

package com.android.systemui.ext.notification.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.constraintlayout.widget.ConstraintLayout
import com.android.compose.theme.PlatformTheme
import com.android.systemui.ext.notification.NotificationStyle
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.ext.ui.extPressScale
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.res.R
import com.android.systemui.statusbar.StatusBarState
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 通知中心顶部栏：与控制中心 Header 视觉像素级对齐（32sp 等宽时间 + 14sp 日期 + 40dp 圆形设置按钮）。
 * 分离面板开启时显示。
 */
@Composable
private fun NotificationHeaderContent(onOpenSettings: () -> Unit) {
    if (!NotificationStyle.showUnifiedHeaderState) return
    val context = LocalContext.current
    val view = LocalView.current
    val colors = ExtColors.current
    var clock by remember { mutableStateOf(readClock(context)) }

    DisposableEffect(context) {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    clock = readClock(context)
                }
            }
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        clock = readClock(context)
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // 避免重复解注册
            }
        }
    }

    Box(
        Modifier.fillMaxWidth()
            .padding(
                top = dimensionResource(R.dimen.overlay_qs_layout_vertical_padding),
                start = dimensionResource(R.dimen.qs_horizontal_margin),
                end = dimensionResource(R.dimen.qs_horizontal_margin),
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(
            Modifier.widthIn(max = 480.dp)
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, bottom = 4.dp),
            horizontalArrangement = spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f), horizontalArrangement = spacedBy(10.dp)) {
                Text(
                    clock.time,
                    Modifier.alignByBaseline(),
                    color = colors.text,
                    maxLines = 1,
                    style =
                        TextStyle(
                            fontSize = 32.sp,
                            lineHeight = 42.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                )
                Text(
                    clock.date,
                    Modifier.alignByBaseline(),
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style =
                        TextStyle(
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                )
            }
            Box(
                Modifier.extPressScale()
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(colors.glass)
                    .clickable(role = Role.Button) {
                        ExtHaptics.click(view)
                        onOpenSettings()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_ext_gear),
                    stringResource(R.string.ext_notif_settings),
                    Modifier.size(21.dp),
                    tint = colors.text,
                )
            }
        }
    }
}

private data class ClockText(val time: String, val date: String)

private fun readClock(context: Context): ClockText {
    val now = Date()
    val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
    val is24Hour = DateFormat.is24HourFormat(context)
    val timePattern =
        DateFormat.getBestDateTimePattern(locale, if (is24Hour) "Hm" else "hm")
            .filterNot { it == 'a' || it == 'B' || it == 'b' }
            .trim()
    val datePattern = DateFormat.getBestDateTimePattern(locale, "MMMdEEE")
    return ClockText(
        SimpleDateFormat(timePattern, locale).format(now),
        SimpleDateFormat(datePattern, locale).format(now),
    )
}

/** 挂载并同步通知中心统一顶部栏，只在主线程调用。 */
object NotificationHeaderStyle {
    private var headerViewRef: WeakReference<ComposeView>? = null
    private var legacyHeaderRef: WeakReference<View>? = null
    private var hidLegacyClock = false

    @JvmStatic
    fun attach(container: ViewGroup?, activityStarter: ActivityStarter) {
        if (container == null) return
        val existing = headerViewRef?.get()
        if (existing != null && existing.parent === container) return
        val view =
            ComposeView(container.context).apply {
                visibility = View.GONE
                setContent {
                    PlatformTheme {
                        NotificationHeaderContent(
                            onOpenSettings = {
                                activityStarter.postStartActivityDismissingKeyguard(
                                    Intent(Settings.ACTION_NOTIFICATION_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    0,
                                )
                            }
                        )
                    }
                }
            }
        val lp =
            ConstraintLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                .apply {
                    topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                    startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                    endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                }
        container.addView(view, lp)
        headerViewRef = WeakReference(view)
    }

    @JvmStatic
    fun reservedTopPaddingPx(panelView: View, quickQsHeaderHeight: Float): Float {
        if (!NotificationStyle.showUnifiedHeader) return quickQsHeaderHeight
        val density = panelView.resources.displayMetrics.density
        return quickQsHeaderHeight + (HEADER_RESERVED_DP * density).toInt()
    }

    @JvmStatic
    fun sync(
        panelView: View,
        notifView: View?,
        barState: Int,
        shadeExpansion: Float,
        qsExpansionFraction: Float,
        quickQsHeaderHeight: Float,
    ) {
        val headerView = headerViewRef?.get()?.takeIf { it.isAttachedToWindow }
        val headerParent = headerView?.parent as? ViewGroup
        if (
            headerView != null &&
                headerParent != null &&
                headerParent.indexOfChild(headerView) != headerParent.childCount - 1
        ) {
            headerParent.bringChildToFront(headerView)
        }
        val active =
            NotificationStyle.showUnifiedHeader &&
                // 锁屏上拉下来的面板（SHADE_LOCKED）与解锁后保持同一个顶部栏
                barState != StatusBarState.KEYGUARD &&
                shadeExpansion > 0.01f &&
                notifView != null
        val notifAlpha = notifView?.transitionAlpha ?: 0f
        val showNow = active && notifAlpha > 0.01f && (qsExpansionFraction < 0.99f || notifAlpha > 0.05f)

        if (headerView != null) {
            if (!showNow) {
                if (headerView.visibility != View.GONE) {
                    headerView.visibility = View.GONE
                    headerView.alpha = 0f
                }
            } else {
                val lp = headerView.layoutParams as? ViewGroup.MarginLayoutParams
                val topMargin = quickQsHeaderHeight.toInt()
                if (lp != null && lp.topMargin != topMargin) {
                    lp.topMargin = topMargin
                    headerView.layoutParams = lp
                }
                val expandAlpha = ((shadeExpansion - 0.1f) / 0.6f).coerceIn(0f, 1f)
                headerView.alpha = (notifAlpha * expandAlpha).coerceIn(0f, 1f)
                headerView.translationX = notifView!!.translationX
                headerView.scaleX = notifView.scaleX
                headerView.scaleY = notifView.scaleY
                headerView.translationY = -((1f - expandAlpha) * 16f * panelView.resources.displayMetrics.density)
                if (headerView.visibility != View.VISIBLE) {
                    headerView.visibility = View.VISIBLE
                }
            }
        }

        // 仅在通知中心统一顶部栏可见时隐藏原生顶部小字时钟/日期；
        // 不干扰控制中心自身的 ControlCenter.updateHeader()。
        val legacyHeader =
            legacyHeaderRef?.get()?.takeIf { it.isAttachedToWindow }
                ?: panelView.rootView
                    .findViewById<View>(R.id.split_shade_status_bar)
                    ?.also { legacyHeaderRef = WeakReference(it) }
        if (showNow) {
            legacyHeader?.findViewById<View>(R.id.clock)?.transitionAlpha = 0f
            legacyHeader?.findViewById<View>(R.id.date)?.transitionAlpha = 0f
            hidLegacyClock = true
        } else if (hidLegacyClock) {
            if (!active || qsExpansionFraction <= 0.01f) {
                legacyHeader?.findViewById<View>(R.id.clock)?.transitionAlpha = 1f
                legacyHeader?.findViewById<View>(R.id.date)?.transitionAlpha = 1f
            }
            hidLegacyClock = false
        }
    }

    private const val HEADER_RESERVED_DP = 74f
}
