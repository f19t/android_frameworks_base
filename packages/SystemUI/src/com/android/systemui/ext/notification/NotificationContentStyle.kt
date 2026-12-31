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

import android.app.Notification
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.ProgressBar
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.isVisible
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.internal.widget.NotificationActionListLayout
import com.android.internal.widget.NotificationExpandButton
import com.android.internal.widget.NotificationProgressBar
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow

/**
 * 通知卡片内部样式收敛，对应主仓库 docs/视觉规范.md：
 * - 标准模板动作按钮胶囊化（高 36dp、左右 16dp、间距 8dp、浅填充底色、双段按压缩放与触感）。
 *   跳过 CallStyle 来电通知，避免破坏接听绿/拒接红强调按钮。
 * - 进度条与展开按钮收敛为固定蓝色主色，消除 Material You 壁纸取色割裂感。
 * - 动作按钮放得下时等宽排列，两端与通知图标对齐，横幅和展开的卡片一致。
 * - 不使用应用指定的整张底色（[withoutColorizedBackground]），卡片颜色保持统一。
 * - 跳过第三方自定义 RemoteViews；关闭开关后按快照完整还原。
 */
object NotificationContentStyle {
    private class ActionSnapshot(
        val background: Drawable?,
        val textColors: ColorStateList?,
        val paddingLeft: Int,
        val paddingTop: Int,
        val paddingRight: Int,
        val paddingBottom: Int,
        val minHeight: Int,
        val minimumHeight: Int,
        val textSizePx: Float,
        val typeface: Typeface?,
        val gravity: Int,
        val allCaps: Boolean,
        val marginStart: Int,
        val marginEnd: Int,
        var appliedExt: Boolean = false,
    )

    private class ProgressSnapshot(
        val progressTint: ColorStateList?,
        val indeterminateTint: ColorStateList?,
        val backgroundTint: ColorStateList?,
        var appliedExt: Boolean = false,
    )

    @JvmStatic
    fun applyTemplate(
        row: ExpandableNotificationRow,
        actionsContainer: View?,
        actions: ViewGroup?,
        progressBar: ProgressBar?,
    ) {
        val notification = row.entryAdapter?.sbn?.notification
        val isCallStyle = notification?.isStyle(Notification.CallStyle::class.java) == true

        if (actions != null && !isCallStyle) {
            styleActions(actions)
        }
        // 外卖、打车用的分段进度条自己按分段上色，再着色会整条消失
        if (progressBar != null && progressBar !is NotificationProgressBar) {
            styleProgressBar(progressBar)
        }
        // actionsContainer 仅在需要时保留原生高度与偏移逻辑，这里不改其布局
        if (actionsContainer != null && NotificationStyle.enabled) {
            actionsContainer.background = null
        }
    }

    @JvmStatic
    fun applyHeader(row: ExpandableNotificationRow, expandButton: NotificationExpandButton?) {
        if (expandButton == null) return
        if (!NotificationStyle.enabled) {
            if (expandButton.getTag(R.id.ext_notif_expand_snapshot) == true) {
                expandButton.setTag(R.id.ext_notif_expand_snapshot, null)
            }
            return
        }
        val ctx = row.context
        val colors = NotificationStyle.colors(ctx)
        expandButton.setDefaultPillColor(colors.glassFill.toArgb())
        expandButton.setDefaultTextColor(colors.text.toArgb())
        expandButton.setHighlightPillColor(colors.accent.toArgb())
        expandButton.setHighlightTextColor(Color.WHITE)
        expandButton.setTag(R.id.ext_notif_expand_snapshot, true)
    }

    private fun styleActions(actions: ViewGroup) {
        val ctx = actions.context
        val density = ctx.resources.displayMetrics.density
        val enabled = NotificationStyle.enabled

        val heightPx = (36f * density).toInt()
        val horizPadPx = (16f * density).toInt()
        val gapPx = (8f * density).toInt()
        val cornerPx = heightPx / 2f

        val colors = NotificationStyle.colors(ctx)
        val bgColor = colors.glassFill.toArgb()
        val rippleColor = colors.fillPressed.toArgb()
        val textColor = colors.text.toArgb()
        val disabledTextColor = (textColor and 0x00FFFFFF) or (0x66 shl 24)
        val textColorStateList =
            ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(disabledTextColor, textColor),
            )

        val count = actions.childCount
        val evenly =
            enabled && fitsEvenly(actions, density, horizPadPx = horizPadPx, gapPx = gapPx)
        // 系统每次重新填充内容时会按通知自己的设置重设，这里只需要在样式开启时改
        if (evenly) (actions as? NotificationActionListLayout)?.setEvenlyDividedMode(true)
        val lastVisible = (count - 1 downTo 0).firstOrNull { actions.getChildAt(it).isVisible } ?: -1
        for (i in 0 until count) {
            val button = actions.getChildAt(i) as? Button ?: continue
            val lp = button.layoutParams as? ViewGroup.MarginLayoutParams
            val snap =
                (button.getTag(R.id.ext_notif_action_snapshot) as? ActionSnapshot)
                    ?: ActionSnapshot(
                            background = button.background,
                            textColors = button.textColors,
                            paddingLeft = button.paddingLeft,
                            paddingTop = button.paddingTop,
                            paddingRight = button.paddingRight,
                            paddingBottom = button.paddingBottom,
                            minHeight = button.minHeight,
                            minimumHeight = button.minimumHeight,
                            textSizePx = button.textSize,
                            typeface = button.typeface,
                            gravity = button.gravity,
                            allCaps = button.isAllCaps,
                            marginStart = lp?.marginStart ?: 0,
                            marginEnd = lp?.marginEnd ?: 0,
                        )
                        .also { button.setTag(R.id.ext_notif_action_snapshot, it) }

            if (!enabled) {
                if (snap.appliedExt) {
                    restoreAction(button, lp, snap)
                    snap.appliedExt = false
                }
                continue
            }

            val base =
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = cornerPx
                    setColor(bgColor)
                }
            val mask =
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = cornerPx
                    setColor(Color.WHITE)
                }
            button.background = RippleDrawable(ColorStateList.valueOf(rippleColor), base, mask)
            button.setTextColor(textColorStateList)
            button.setPadding(horizPadPx, 0, horizPadPx, 0)
            button.minHeight = heightPx
            button.minimumHeight = heightPx
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, ACTION_TEXT_SP)
            button.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            button.gravity = Gravity.CENTER
            button.isAllCaps = false

            if (lp != null) {
                // 等宽时两端与图标对齐；否则首个按钮保留系统的左边距，避免顶到卡片边
                lp.marginStart =
                    when {
                        i > 0 -> gapPx
                        evenly -> (EDGE_DP * density).toInt()
                        else -> snap.marginStart
                    }
                // 容器右侧系统已经留了 12dp
                lp.marginEnd =
                    if (evenly && i == lastVisible) {
                        ((EDGE_DP - CONTAINER_END_DP) * density).toInt()
                    } else {
                        0
                    }
                button.layoutParams = lp
            }

            installActionPressAndHaptics(button)
            snap.appliedExt = true
        }
    }

    /** 三个以内、等宽后文字都不会被截断时才等宽排列。 */
    private fun fitsEvenly(
        actions: ViewGroup,
        density: Float,
        horizPadPx: Int,
        gapPx: Int,
    ): Boolean {
        val buttons =
            (0 until actions.childCount).map { actions.getChildAt(it) }.filter { it.isVisible }
        if (buttons.size < 2 || buttons.size > MAX_EVEN_BUTTONS) return false
        // 布局还没测量，用屏幕宽度减去卡片外边距和两端留白估算
        val screenWidth = actions.resources.displayMetrics.widthPixels
        val available =
            screenWidth - 2 * (CARD_MARGIN_DP + EDGE_DP) * density - gapPx * (buttons.size - 1)
        val textWidth = available / buttons.size - horizPadPx * 2
        val paint = Paint()
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        paint.textSize =
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                ACTION_TEXT_SP,
                actions.resources.displayMetrics,
            )
        return buttons.all { it is Button && paint.measureText(it.text.toString()) <= textWidth }
    }

    /**
     * 去掉应用指定的整张底色，返回用于填充界面的通知。
     *
     * 只改副本。系统排序时还要看原通知的这个标记，不能动。音乐和来电有自己的样式，不处理。
     */
    @JvmStatic
    fun withoutColorizedBackground(notification: Notification): Notification {
        if (
            !NotificationStyle.enabled ||
                !notification.isColorized ||
                notification.isMediaNotification ||
                notification.isStyle(Notification.CallStyle::class.java)
        ) {
            return notification
        }
        return notification.clone().apply { extras.putBoolean(Notification.EXTRA_COLORIZED, false) }
    }

    private fun restoreAction(
        button: Button,
        lp: ViewGroup.MarginLayoutParams?,
        snap: ActionSnapshot,
    ) {
        button.background = snap.background
        if (snap.textColors != null) {
            button.setTextColor(snap.textColors)
        }
        button.setPadding(
            snap.paddingLeft,
            snap.paddingTop,
            snap.paddingRight,
            snap.paddingBottom,
        )
        button.minHeight = snap.minHeight
        button.minimumHeight = snap.minimumHeight
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, snap.textSizePx)
        button.typeface = snap.typeface
        button.gravity = snap.gravity
        button.isAllCaps = snap.allCaps
        if (lp != null) {
            lp.marginStart = snap.marginStart
            lp.marginEnd = snap.marginEnd
            button.layoutParams = lp
        }
        button.setOnTouchListener(null)
        (button.getTag(R.id.ext_action_spring_x) as? SpringAnimation)?.cancel()
        (button.getTag(R.id.ext_action_spring_y) as? SpringAnimation)?.cancel()
        button.scaleX = 1f
        button.scaleY = 1f
    }

    private fun styleProgressBar(progressBar: ProgressBar) {
        val snap =
            (progressBar.getTag(R.id.ext_notif_progress_snapshot) as? ProgressSnapshot)
                ?: ProgressSnapshot(
                        progressTint = progressBar.progressTintList,
                        indeterminateTint = progressBar.indeterminateTintList,
                        backgroundTint = progressBar.progressBackgroundTintList,
                    )
                    .also { progressBar.setTag(R.id.ext_notif_progress_snapshot, it) }

        if (!NotificationStyle.enabled) {
            if (snap.appliedExt) {
                progressBar.progressTintList = snap.progressTint
                progressBar.indeterminateTintList = snap.indeterminateTint
                progressBar.progressBackgroundTintList = snap.backgroundTint
                snap.appliedExt = false
            }
            return
        }

        val ctx = progressBar.context
        val accentList = ColorStateList.valueOf(NotificationStyle.accentColor(ctx))
        val trackList = ColorStateList.valueOf(NotificationStyle.glassFillColor(ctx))
        progressBar.progressTintList = accentList
        progressBar.indeterminateTintList = accentList
        progressBar.progressBackgroundTintList = trackList
        snap.appliedExt = true
    }

    /** 双段按压缩放（按下无回弹、松开弹性）与触感反馈，不消费事件以保留原生动作与回复。 */
    private fun installActionPressAndHaptics(button: View) {
        val pressInterpolator = DecelerateInterpolator()
        button.setOnTouchListener { v, event ->
            if (!v.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    (v.getTag(R.id.ext_action_spring_x) as? SpringAnimation)?.cancel()
                    (v.getTag(R.id.ext_action_spring_y) as? SpringAnimation)?.cancel()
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
            (view.getTag(R.id.ext_action_spring_x) as? SpringAnimation)
                ?: SpringAnimation(view, DynamicAnimation.SCALE_X, 1f).apply {
                    spring =
                        SpringForce(1f).apply {
                            dampingRatio = 0.75f
                            stiffness = 632f
                        }
                    view.setTag(R.id.ext_action_spring_x, this)
                }
        val sy =
            (view.getTag(R.id.ext_action_spring_y) as? SpringAnimation)
                ?: SpringAnimation(view, DynamicAnimation.SCALE_Y, 1f).apply {
                    spring =
                        SpringForce(1f).apply {
                            dampingRatio = 0.75f
                            stiffness = 632f
                        }
                    view.setTag(R.id.ext_action_spring_y, this)
                }
        sx.animateToFinalPosition(1f)
        sy.animateToFinalPosition(1f)
    }

    private const val PRESS_SCALE = 0.96f
    private const val ACTION_TEXT_SP = 14f
    private const val MAX_EVEN_BUTTONS = 3

    /** 按钮两端到卡片边的距离，与通知图标的左边距相同。 */
    private const val EDGE_DP = 16f
    private const val CONTAINER_END_DP = 12f
    private const val CARD_MARGIN_DP = 16f
}
