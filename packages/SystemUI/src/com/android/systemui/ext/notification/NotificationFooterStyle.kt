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

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.footer.ui.view.FooterView
import com.android.systemui.statusbar.notification.row.FooterViewButton
import java.util.WeakHashMap

/**
 * 通知中心底部操作区样式，对应主仓库 docs/视觉规范.md：
 * 居中并排“管理”和“全部清除”两个高 44dp 圆胶囊按钮，隐藏重复的历史图标按钮，
 * 并挂载按压缩放与统一触感。关闭开关后完整恢复原生布局与外观。
 */
object NotificationFooterStyle {
    private class Snapshot(
        val originalConstraints: ConstraintSet,
        val settingsText: CharSequence?,
        val settingsStartDrawable: Drawable?,
        val settingsPaddingLeft: Int,
        val settingsPaddingTop: Int,
        val settingsPaddingRight: Int,
        val settingsPaddingBottom: Int,
        val clearAllPaddingLeft: Int,
        val clearAllPaddingTop: Int,
        val clearAllPaddingRight: Int,
        val clearAllPaddingBottom: Int,
        val clearAllTextSizePx: Float,
        val settingsTextSizePx: Float,
        val settingsTypeface: Typeface?,
        val clearAllTypeface: Typeface?,
        val contentPaddingTop: Int,
        val contentPaddingBottom: Int,
        var desiredHistoryVisible: Boolean = false,
        var appliedExt: Boolean = false,
    )

    private class EmptyFooterSnapshot(
        val background: Drawable?,
        val paddingLeft: Int,
        val paddingTop: Int,
        val paddingRight: Int,
        val paddingBottom: Int,
        val minHeight: Int,
        var appliedExt: Boolean = false,
    )

    private val snapshots = WeakHashMap<View, Snapshot>()

    @JvmStatic
    fun onHistoryVisibilityChanged(footer: View, historyBtn: View, visible: Boolean): Boolean {
        val snap = snapshots[footer]
        if (snap != null) {
            snap.desiredHistoryVisible = visible
        }
        return if (NotificationStyle.enabled) {
            historyBtn.visibility = View.GONE
        if (footer is FooterView && !footer.isClearAllButtonVisible()) {
            clearAllBtn.visibility = View.GONE
        }
            true
        } else {
            false
        }
    }

    @JvmStatic
    fun apply(
        footer: View,
        content: View?,
        settingsBtn: FooterViewButton?,
        historyBtn: FooterViewButton?,
        clearAllBtn: FooterViewButton?,
        messageView: TextView?,
    ) {
        if (settingsBtn == null || historyBtn == null || clearAllBtn == null) return
        val container = settingsBtn.parent as? ConstraintLayout ?: return

        val snap =
            snapshots.getOrPut(footer) {
                val cs = ConstraintSet().apply { clone(container) }
                Snapshot(
                    originalConstraints = cs,
                    settingsText = settingsBtn.text,
                    settingsStartDrawable = settingsBtn.compoundDrawablesRelative[0],
                    settingsPaddingLeft = settingsBtn.paddingLeft,
                    settingsPaddingTop = settingsBtn.paddingTop,
                    settingsPaddingRight = settingsBtn.paddingRight,
                    settingsPaddingBottom = settingsBtn.paddingBottom,
                    clearAllPaddingLeft = clearAllBtn.paddingLeft,
                    clearAllPaddingTop = clearAllBtn.paddingTop,
                    clearAllPaddingRight = clearAllBtn.paddingRight,
                    clearAllPaddingBottom = clearAllBtn.paddingBottom,
                    clearAllTextSizePx = clearAllBtn.textSize,
                    settingsTextSizePx = settingsBtn.textSize,
                    settingsTypeface = settingsBtn.typeface,
                    clearAllTypeface = clearAllBtn.typeface,
                    contentPaddingTop = content?.paddingTop ?: 0,
                    contentPaddingBottom = content?.paddingBottom ?: 0,
                    desiredHistoryVisible = historyBtn.visibility == View.VISIBLE,
                )
            }

        if (!NotificationStyle.enabled) {
            if (snap.appliedExt) {
                restore(container, content, settingsBtn, historyBtn, clearAllBtn, snap)
                snap.appliedExt = false
            }
            return
        }

        val ctx = footer.context
        val density = ctx.resources.displayMetrics.density
        val heightPx = (44f * density).toInt()
        val horizPadPx = (20f * density).toInt()
        val gapPx = (12f * density).toInt()
        val cornerPx = heightPx / 2f
        val night = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val colors = if (night == Configuration.UI_MODE_NIGHT_YES) ExtColors.Dark else ExtColors.Light
        val bgArgb = colors.glass.toArgb()
        val rippleArgb = colors.glassFill.toArgb()
        val textArgb = colors.text.toArgb()

        if (!snap.appliedExt) {
            val cs = ConstraintSet().apply { clone(container) }
            cs.clear(settingsBtn.id)
            cs.clear(clearAllBtn.id)

            cs.constrainWidth(settingsBtn.id, ConstraintSet.WRAP_CONTENT)
            cs.constrainHeight(settingsBtn.id, heightPx)
            cs.constrainWidth(clearAllBtn.id, ConstraintSet.WRAP_CONTENT)
            cs.constrainHeight(clearAllBtn.id, heightPx)

            cs.connect(settingsBtn.id, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            cs.connect(
                settingsBtn.id,
                ConstraintSet.BOTTOM,
                ConstraintSet.PARENT_ID,
                ConstraintSet.BOTTOM,
            )
            cs.connect(clearAllBtn.id, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
            cs.connect(
                clearAllBtn.id,
                ConstraintSet.BOTTOM,
                ConstraintSet.PARENT_ID,
                ConstraintSet.BOTTOM,
            )

            cs.createHorizontalChainRtl(
                ConstraintSet.PARENT_ID,
                ConstraintSet.START,
                ConstraintSet.PARENT_ID,
                ConstraintSet.END,
                intArrayOf(settingsBtn.id, clearAllBtn.id),
                null,
                ConstraintSet.CHAIN_PACKED,
            )
            cs.setMargin(clearAllBtn.id, ConstraintSet.START, gapPx)
            cs.setGoneMargin(clearAllBtn.id, ConstraintSet.START, 0)
            cs.setMargin(settingsBtn.id, ConstraintSet.END, 0)
            cs.setGoneMargin(settingsBtn.id, ConstraintSet.END, 0)
            cs.applyTo(container)

            content?.setPadding(
                content.paddingLeft,
                (16f * density).toInt(),
                content.paddingRight,
                (28f * density).toInt(),
            )
            snap.appliedExt = true
        }

        historyBtn.visibility = View.GONE
        if (footer is FooterView && !footer.isClearAllButtonVisible()) {
            clearAllBtn.visibility = View.GONE
        }

        stylePillButton(
            button = settingsBtn,
            text = ctx.getString(R.string.manage_notifications_text),
            bgColor = bgArgb,
            rippleColor = rippleArgb,
            textColor = textArgb,
            cornerRadiusPx = cornerPx,
            horizontalPaddingPx = horizPadPx,
        )
        settingsBtn.setCompoundDrawablesRelative(null, null, null, null)
        settingsBtn.contentDescription = ctx.getString(R.string.ext_notif_settings)

        stylePillButton(
            button = clearAllBtn,
            text = clearAllBtn.text,
            bgColor = bgArgb,
            rippleColor = rippleArgb,
            textColor = textArgb,
            cornerRadiusPx = cornerPx,
            horizontalPaddingPx = horizPadPx,
        )

        messageView?.setTextColor(textArgb)
        messageView?.compoundDrawableTintList = ColorStateList.valueOf(textArgb)

        installPressAndHaptics(settingsBtn)
        installPressAndHaptics(clearAllBtn)
        settingsBtn.setOnLongClickListener { v ->
            ExtHaptics.longPress(v)
            historyBtn.callOnClick()
            true
        }
    }

    /** 将空态底部的“通知历史 / 管理”文字按钮装饰为半透明胶囊按钮。 */
    @JvmStatic
    fun styleEmptyFooter(footerText: TextView?) {
        if (footerText == null) return
        val snap =
            (footerText.getTag(R.id.ext_empty_footer_snapshot) as? EmptyFooterSnapshot)
                ?: EmptyFooterSnapshot(
                        background = footerText.background,
                        paddingLeft = footerText.paddingLeft,
                        paddingTop = footerText.paddingTop,
                        paddingRight = footerText.paddingRight,
                        paddingBottom = footerText.paddingBottom,
                        minHeight = footerText.minHeight,
                    )
                    .also { footerText.setTag(R.id.ext_empty_footer_snapshot, it) }

        if (!NotificationStyle.enabled) {
            if (snap.appliedExt) {
                footerText.background = snap.background
                footerText.setPadding(
                    snap.paddingLeft,
                    snap.paddingTop,
                    snap.paddingRight,
                    snap.paddingBottom,
                )
                footerText.minHeight = snap.minHeight
                footerText.setOnTouchListener(null)
                footerText.scaleX = 1f
                footerText.scaleY = 1f
                snap.appliedExt = false
            }
            return
        }

        val ctx = footerText.context
        val density = ctx.resources.displayMetrics.density
        val minHeightPx = (36f * density).toInt()
        val horizPadPx = (16f * density).toInt()
        val vertPadPx = (8f * density).toInt()
        val cornerPx = minHeightPx / 2f
        val base =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerPx
                setColor(NotificationStyle.cardColor(ctx))
                setStroke(
                    NotificationStyle.cardStrokeWidthPx(ctx),
                    NotificationStyle.cardStrokeColor(ctx),
                )
            }
        val mask =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerPx
                setColor(Color.WHITE)
            }
        footerText.background =
            RippleDrawable(ColorStateList.valueOf(NotificationStyle.glassFillColor(ctx)), base, mask)
        footerText.setPadding(horizPadPx, vertPadPx, horizPadPx, vertPadPx)
        footerText.minHeight = minHeightPx
        footerText.gravity = Gravity.CENTER
        installPressAndHaptics(footerText)
        snap.appliedExt = true
    }

    private fun stylePillButton(
        button: FooterViewButton,
        text: CharSequence?,
        bgColor: Int,
        rippleColor: Int,
        textColor: Int,
        cornerRadiusPx: Float,
        horizontalPaddingPx: Int,
    ) {
        val ctx = button.context
        val base =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerRadiusPx
                setColor(bgColor)
                setStroke(
                    NotificationStyle.cardStrokeWidthPx(ctx),
                    NotificationStyle.cardStrokeColor(ctx),
                )
            }
        val mask =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerRadiusPx
                setColor(Color.WHITE)
            }
        button.background = RippleDrawable(ColorStateList.valueOf(rippleColor), base, mask)
        button.setTextColor(textColor)
        button.text = text
        button.gravity = Gravity.CENTER
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        button.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        button.isAllCaps = false
        button.setPadding(horizontalPaddingPx, 0, horizontalPaddingPx, 0)
        button.minWidth = 0
        button.minimumWidth = 0
    }

    private fun restore(
        container: ConstraintLayout,
        content: View?,
        settingsBtn: FooterViewButton,
        historyBtn: FooterViewButton,
        clearAllBtn: FooterViewButton,
        snap: Snapshot,
    ) {
        snap.originalConstraints.applyTo(container)
        content?.setPadding(
            content.paddingLeft,
            snap.contentPaddingTop,
            content.paddingRight,
            snap.contentPaddingBottom,
        )
        settingsBtn.text = snap.settingsText
        settingsBtn.setCompoundDrawablesRelative(snap.settingsStartDrawable, null, null, null)
        settingsBtn.setPadding(
            snap.settingsPaddingLeft,
            snap.settingsPaddingTop,
            snap.settingsPaddingRight,
            snap.settingsPaddingBottom,
        )
        settingsBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, snap.settingsTextSizePx)
        settingsBtn.typeface = snap.settingsTypeface
        settingsBtn.setOnTouchListener(null)
        settingsBtn.setOnLongClickListener(null)
        settingsBtn.scaleX = 1f
        settingsBtn.scaleY = 1f

        clearAllBtn.setPadding(
            snap.clearAllPaddingLeft,
            snap.clearAllPaddingTop,
            snap.clearAllPaddingRight,
            snap.clearAllPaddingBottom,
        )
        clearAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, snap.clearAllTextSizePx)
        clearAllBtn.typeface = snap.clearAllTypeface
        clearAllBtn.setOnTouchListener(null)
        clearAllBtn.scaleX = 1f
        clearAllBtn.scaleY = 1f

        historyBtn.visibility = if (snap.desiredHistoryVisible) View.VISIBLE else View.GONE
    }

    /** 双段按压缩放（按下无回弹、松开弹性）与点击触感，不消费事件以保留原生点击。 */
    private fun installPressAndHaptics(button: View) {
        val pressInterpolator = DecelerateInterpolator()
        button.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    (v.getTag(R.id.ext_footer_spring_x) as? SpringAnimation)?.cancel()
                    (v.getTag(R.id.ext_footer_spring_y) as? SpringAnimation)?.cancel()
                    v.animate()
                        .scaleX(PRESS_SCALE)
                        .scaleY(PRESS_SCALE)
                        .setDuration(120L)
                        .setInterpolator(pressInterpolator)
                        .start()
                }
                MotionEvent.ACTION_UP -> {
                    v.animate().cancel()
                    springBack(v)
                    ExtHaptics.click(v)
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    springBack(v)
                }
            }
            false
        }
    }

    private fun springBack(view: View) {
        val sx =
            (view.getTag(R.id.ext_footer_spring_x) as? SpringAnimation)
                ?: SpringAnimation(view, DynamicAnimation.SCALE_X, 1f).apply {
                    spring =
                        SpringForce(1f).apply {
                            dampingRatio = 0.75f
                            stiffness = 632f
                        }
                    view.setTag(R.id.ext_footer_spring_x, this)
                }
        val sy =
            (view.getTag(R.id.ext_footer_spring_y) as? SpringAnimation)
                ?: SpringAnimation(view, DynamicAnimation.SCALE_Y, 1f).apply {
                    spring =
                        SpringForce(1f).apply {
                            dampingRatio = 0.75f
                            stiffness = 632f
                        }
                    view.setTag(R.id.ext_footer_spring_y, this)
                }
        sx.animateToFinalPosition(1f)
        sy.animateToFinalPosition(1f)
    }

    private const val PRESS_SCALE = 0.96f
}
