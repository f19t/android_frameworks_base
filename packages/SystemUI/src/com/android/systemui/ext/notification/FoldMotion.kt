/*
 * Copyright (C) 2027 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.animation.ValueAnimator
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/** 主仓库 docs/视觉规范.md 里的四种弹簧，给 View 界面用。Compose 界面用 ExtMotion。 */
internal enum class FoldSpring(val stiffness: Float, val damping: Float) {
    OPEN(204f, 0.80f),
    CLOSE(305f, 0.90f),
    CONTROL(632f, 0.75f),
    FADE(632f, 1f),
}

/**
 * 一个由弹簧推动的数值。途中改目标会带着当前速度接着走，不会跳。
 *
 * @param step 小于这个变化就算停下。0～1 的进度用默认值，像素用 1
 * @param onSettled 停稳后调用一次，中途改目标或 [set] 不算。最后一帧的 [onChange] 里 [isRunning] 仍为 true
 */
internal class FoldMotion(
    start: Float,
    step: Float = 0.001f,
    private val onChange: () -> Unit,
    private val onSettled: () -> Unit = {},
) {
    private val holder = FloatValueHolder(start)
    private val animation =
        SpringAnimation(holder).apply {
            spring = SpringForce(start)
            minimumVisibleChange = step
            addUpdateListener { _, _, _ -> onChange() }
            addEndListener { _, canceled, _, _ -> if (!canceled) onSettled() }
        }

    val value: Float
        get() = holder.value

    val isRunning: Boolean
        get() = animation.isRunning

    fun to(target: Float, kind: FoldSpring) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            snap(target)
            return
        }
        animation.spring.setStiffness(kind.stiffness).setDampingRatio(kind.damping)
        animation.animateToFinalPosition(target)
    }

    /** 直接到位，不通知 [onChange]。 */
    fun set(target: Float) {
        animation.cancel()
        animation.setStartVelocity(0f)
        holder.value = target
    }

    fun snap(target: Float) {
        set(target)
        onChange()
        onSettled()
    }
}

internal fun mix(from: Float, to: Float, amount: Float): Float = from + (to - from) * amount

/** 进度从 [start] 走到 [end] 时，返回 0～1。 */
internal fun ramp(start: Float, end: Float, value: Float): Float =
    ((value - start) / (end - start)).coerceIn(0f, 1f)
