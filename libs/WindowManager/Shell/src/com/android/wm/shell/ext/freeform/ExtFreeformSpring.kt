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

package com.android.wm.shell.ext.freeform

import android.view.Choreographer
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 可打断、保留当前位置与速度的轻量弹簧动画器，仅驱动小窗 (x, y, scale) 过渡。
 */
class ExtFreeformSpring(
    private val onUpdate: (x: Float, y: Float, scale: Float) -> Unit,
    private val onEnd: (() -> Unit)? = null,
) : Choreographer.FrameCallback {
    private val choreographer = Choreographer.getInstance()
    private var running = false
    private var lastFrameNanos = 0L

    private var x = 0f
    private var y = 0f
    private var s = 1f
    private var vx = 0f
    private var vy = 0f
    private var vs = 0f
    private var tx = 0f
    private var ty = 0f
    private var ts = 1f
    private var stiffness = ExtFreeformConfig.SPRING_OPEN_STIFFNESS
    private var dampingRatio = ExtFreeformConfig.SPRING_OPEN_DAMPING

    val isRunning: Boolean
        get() = running

    fun animateTo(
        startX: Float,
        startY: Float,
        startScale: Float,
        targetX: Float,
        targetY: Float,
        targetScale: Float,
        stiffness: Float = ExtFreeformConfig.SPRING_OPEN_STIFFNESS,
        dampingRatio: Float = ExtFreeformConfig.SPRING_OPEN_DAMPING,
        velX: Float = vx,
        velY: Float = vy,
        velScale: Float = vs,
    ) {
        if (!running) {
            x = startX
            y = startY
            s = startScale
        }
        vx = velX
        vy = velY
        vs = velScale
        tx = targetX
        ty = targetY
        ts = targetScale
        this.stiffness = stiffness
        this.dampingRatio = dampingRatio
        if (!running) {
            running = true
            lastFrameNanos = 0L
            choreographer.postFrameCallback(this)
        }
    }

    fun cancel() {
        if (!running) return
        running = false
        choreographer.removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        if (lastFrameNanos == 0L) {
            lastFrameNanos = frameTimeNanos
            choreographer.postFrameCallback(this)
            return
        }
        val dt = ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
        lastFrameNanos = frameTimeNanos

        val c = 2f * dampingRatio * sqrt(stiffness)
        val ax = stiffness * (tx - x) - c * vx
        val ay = stiffness * (ty - y) - c * vy
        val as_ = stiffness * (ts - s) - c * vs
        vx += ax * dt
        vy += ay * dt
        vs += as_ * dt
        x += vx * dt
        y += vy * dt
        s += vs * dt

        val settled =
            abs(tx - x) < 0.5f &&
                abs(ty - y) < 0.5f &&
                abs(ts - s) < 0.002f &&
                abs(vx) < 10f &&
                abs(vy) < 10f &&
                abs(vs) < 0.05f
        if (settled) {
            x = tx
            y = ty
            s = ts
            vx = 0f
            vy = 0f
            vs = 0f
            running = false
            onUpdate(x, y, s)
            onEnd?.invoke()
        } else {
            onUpdate(x, y, s)
            choreographer.postFrameCallback(this)
        }
    }
}
