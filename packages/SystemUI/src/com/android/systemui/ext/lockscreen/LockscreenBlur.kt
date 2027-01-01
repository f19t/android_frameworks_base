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

package com.android.systemui.ext.lockscreen

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import kotlin.math.roundToInt

/**
 * 在 [view] 后面模糊壁纸，由系统合成器完成。只有模糊，底色由调用方自己画在上面。
 *
 * 合成器不知道控件的透明度，所以每帧把控件和它所有上级的透明度乘起来交给它，
 * 否则锁屏淡出时会留下一块模糊。
 */
class LockscreenBlur(private val view: View, radiusDp: Float) :
    View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    private val radius = LockscreenMetrics(view.context).dp(radiusDp)
    private val cornerRadii = FloatArray(8)
    private val visible = Rect()
    private var drawable: BackgroundBlurDrawable? = null

    var enabled = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                if (view.isAttachedToWindow) create()
            } else {
                release()
            }
            view.invalidate()
        }

    init {
        view.addOnAttachStateChangeListener(this)
    }

    /** 四个角各两个半径，顺序与 [android.graphics.Path.addRoundRect] 相同。 */
    fun setCornerRadii(radii: FloatArray) {
        radii.copyInto(cornerRadii)
        applyCornerRadii()
    }

    /**
     * 声明 [bounds] 这一块需要模糊。这里不画出任何内容，与底色的先后顺序无关。
     *
     * 合成器不理会画布的裁剪，所以先把被裁掉的部分去掉。
     */
    fun draw(canvas: Canvas, bounds: Rect) {
        // 截取控件画面时不是硬件绘制，没有模糊
        val blur = drawable.takeIf { canvas.isHardwareAccelerated } ?: return
        if (!canvas.getClipBounds(visible) || !visible.intersect(bounds)) return
        blur.bounds = visible
        blur.draw(canvas)
    }

    override fun onViewAttachedToWindow(v: View) {
        if (enabled) create()
    }

    override fun onViewDetachedFromWindow(v: View) = release()

    override fun onPreDraw(): Boolean {
        drawable?.let {
            val alpha = (effectiveAlpha() * 255).roundToInt()
            if (alpha != it.alpha) {
                it.alpha = alpha
                view.invalidate()
            }
        }
        return true
    }

    private fun create() {
        if (drawable != null) return
        val root = view.viewRootImpl ?: return
        drawable =
            root.createBackgroundBlurDrawable().apply {
                setBlurRadius(radius)
                // 默认会清掉窗口里已经画好的压暗
                setXfermode(null)
            }
        applyCornerRadii()
        view.viewTreeObserver.addOnPreDrawListener(this)
    }

    private fun release() {
        drawable?.setVisible(false, false)
        drawable = null
        view.viewTreeObserver.removeOnPreDrawListener(this)
    }

    private fun applyCornerRadii() {
        val r = cornerRadii
        // 参数顺序是左下在前、右下在后，与 Path 相反
        drawable?.setCornerRadius(r[0], r[1], r[2], r[3], r[6], r[7], r[4], r[5])
    }

    private fun effectiveAlpha(): Float {
        var alpha = 1f
        var current: View? = view
        while (current != null) {
            if (current.visibility != View.VISIBLE) return 0f
            alpha *= current.alpha * current.transitionAlpha
            current = current.parent as? View
        }
        return alpha.coerceIn(0f, 1f)
    }
}

/** 锁屏底部圆形按钮的样子。点击、长按和防误触都由系统处理。 */
object LockscreenButtons {
    fun apply(view: ImageView, activated: Boolean) {
        val background =
            view.background as? Glass ?: Glass(view).also { view.background = it }
        background.activated = activated
        refresh(view)
    }

    /** 已经换成自己的底，系统不用再加它的模糊层。 */
    fun isApplied(view: ImageView): Boolean = view.background is Glass

    internal fun refresh(view: ImageView) {
        val background = view.background as? Glass ?: return
        view.drawable?.setTint(LockscreenPalette.buttonIcon(background.activated))
        background.invalidateSelf()
    }

    private class Glass(view: View) : Drawable() {
        var activated = false
        private val blur = LockscreenBlur(view, BLUR_DP).apply { enabled = true }
        private val strokeWidth = STROKE_DP * view.resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onBoundsChange(bounds: Rect) {
            val radius = minOf(bounds.width(), bounds.height()) / 2f
            blur.setCornerRadii(FloatArray(8) { radius })
        }

        override fun draw(canvas: Canvas) {
            val radius = minOf(bounds.width(), bounds.height()) / 2f
            val centerX = bounds.exactCenterX()
            val centerY = bounds.exactCenterY()
            blur.draw(canvas, bounds)
            paint.style = Paint.Style.FILL
            paint.color = LockscreenPalette.button(activated)
            canvas.drawCircle(centerX, centerY, radius, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = strokeWidth
            paint.color = LockscreenPalette.buttonStroke()
            canvas.drawCircle(centerX, centerY, radius - strokeWidth / 2, paint)
        }

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private const val BLUR_DP = 24f
    private const val STROKE_DP = 0.5f
}
