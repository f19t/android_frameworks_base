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

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.constraintlayout.widget.ConstraintSet.BOTTOM
import androidx.constraintlayout.widget.ConstraintSet.END
import androidx.constraintlayout.widget.ConstraintSet.LEFT
import androidx.constraintlayout.widget.ConstraintSet.PARENT_ID
import androidx.constraintlayout.widget.ConstraintSet.RIGHT
import androidx.constraintlayout.widget.ConstraintSet.START
import androidx.constraintlayout.widget.ConstraintSet.TOP
import androidx.constraintlayout.widget.ConstraintSet.WRAP_CONTENT
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.android.app.tracing.coroutines.launchTraced as launch
import com.android.internal.graphics.ColorUtils
import com.android.systemui.broadcast.BroadcastDispatcher
import com.android.systemui.common.ui.domain.interactor.ConfigurationInteractor
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.keyguard.ui.viewmodel.DeviceEntryIconViewModel
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeDisplayAware
import dagger.Lazy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * 锁屏的日期、上下两端的压暗，以及底部按钮的位置。
 *
 * 用系统留给厂商的空位接入。它排在按钮的区块之后，所以在这里覆盖按钮的位置。
 */
@SysUISingleton
class LockscreenSection
@Inject
constructor(
    @ShadeDisplayAware private val context: Context,
    private val keyguardInteractor: KeyguardInteractor,
    private val broadcastDispatcher: BroadcastDispatcher,
    @ShadeDisplayAware private val configurationInteractor: ConfigurationInteractor,
    private val deviceEntryIconViewModel: Lazy<DeviceEntryIconViewModel>,
) : KeyguardSection() {
    private var binding: DisposableHandle? = null

    override fun addViews(constraintLayout: ConstraintLayout) {
        constraintLayout.addView(
            TextView(context).apply {
                // 沿用系统日期行的 id，淡入淡出和防烧屏移动由系统照常处理
                id = DATE_ID
                gravity = Gravity.CENTER
                includeFontPadding = false
                isSingleLine = true
                typeface = Typeface.create(Typeface.DEFAULT, 500, /* italic= */ false)
            }
        )
        constraintLayout.background = EdgeShade()
    }

    override fun bindData(constraintLayout: ConstraintLayout) {
        val date = constraintLayout.findViewById<TextView>(DATE_ID) ?: return
        val shade = constraintLayout.background as? EdgeShade
        binding?.dispose()
        binding =
            date.repeatWhenAttached {
                repeatOnLifecycle(Lifecycle.State.CREATED) {
                    launch("$TAG#date") {
                        merge(
                                keyguardInteractor.dozeTimeTick.map {},
                                broadcastDispatcher.broadcastFlow(TIME_FILTER),
                                configurationInteractor.onAnyConfigurationChange,
                            )
                            .collect { updateDate(date) }
                    }
                    launch("$TAG#color") {
                        combine(
                                keyguardInteractor.dozeAmount,
                                LockscreenPalette.changes,
                                configurationInteractor.onAnyConfigurationChange,
                                deviceEntryIconViewModel.get().udfpsLocation,
                            ) { doze, _, _, _ ->
                                doze.coerceIn(0f, 1f)
                            }
                            .collect { doze ->
                                date.setTextColor(
                                    ColorUtils.blendARGB(
                                        LockscreenPalette.clock(context),
                                        LockscreenPalette.AOD,
                                        doze,
                                    )
                                )
                                shade?.update(
                                    LockscreenPalette.wallpaper.value.tone,
                                    lowSensorCenter() != null,
                                    1f - doze,
                                )
                            }
                    }
                    launch("$TAG#buttons") {
                        LockscreenPalette.changes.collect {
                            for (id in BUTTON_IDS) {
                                constraintLayout.findViewById<View>(id)?.let {
                                    LockscreenButtons.refresh(it as ImageView)
                                }
                            }
                        }
                    }
                }
            }
        updateDate(date)
    }

    override fun applyConstraints(constraintSet: ConstraintSet) {
        val metrics = LockscreenMetrics(context)
        constraintSet.apply {
            connect(DATE_ID, START, PARENT_ID, START)
            connect(DATE_ID, END, PARENT_ID, END)
            connect(DATE_ID, TOP, PARENT_ID, TOP, metrics.dateTop)
            constrainWidth(DATE_ID, WRAP_CONTENT)
            constrainHeight(DATE_ID, metrics.dateHeight)

            // 通知和息屏图标都从这条线往下排，它们自己会再加一段固定的间距
            val gap =
                context.resources.getDimensionPixelSize(R.dimen.keyguard_status_view_bottom_margin)
            create(R.id.smart_space_barrier_bottom, ConstraintSet.HORIZONTAL_GUIDELINE)
            setGuidelineBegin(R.id.smart_space_barrier_bottom, metrics.notificationTop - gap)

            val sensorCenter = lowSensorCenter()
            val buttonBottom =
                if (sensorCenter == null) metrics.buttonBottom
                else sensorCenter - metrics.buttonSize / 2
            connect(R.id.start_button, LEFT, PARENT_ID, LEFT, metrics.buttonSide)
            connect(R.id.end_button, RIGHT, PARENT_ID, RIGHT, metrics.buttonSide)
            for (id in BUTTON_IDS) connect(id, BOTTOM, PARENT_ID, BOTTOM, buttonBottom)
        }
    }

    override fun removeViews(constraintLayout: ConstraintLayout) {
        binding?.dispose()
        binding = null
        constraintLayout.removeView(constraintLayout.findViewById(DATE_ID))
        constraintLayout.background = null
    }

    /** 屏下指纹靠近底边时，返回它的中心到屏幕底边的距离，否则为空。 */
    private fun lowSensorCenter(): Int? {
        val viewModel = deviceEntryIconViewModel.get()
        if (!viewModel.isUdfpsSupported.value) return null
        val location = viewModel.udfpsLocation.value ?: return null
        val bounds = context.resources.configuration.windowConfiguration.maxBounds
        // 传感器坐标按竖屏给出，横屏时按钮用默认位置
        if (bounds.width() > bounds.height()) return null
        val distance = bounds.height() - location.centerY.roundToInt()
        return distance.takeIf { it > 0 && it < bounds.height() * LOW_SENSOR }
    }

    private fun updateDate(date: TextView) {
        val locale = date.resources.configuration.locales[0] ?: Locale.getDefault()
        val pattern =
            if (locale.language == Locale.CHINESE.language) {
                "${DateFormat.getBestDateTimePattern(locale, "MMMd")} EEE"
            } else {
                DateFormat.getBestDateTimePattern(locale, "EEEMMMd")
            }
        date.setTextSize(TypedValue.COMPLEX_UNIT_PX, LockscreenMetrics(context).dateTextSize)
        date.text = SimpleDateFormat(pattern, locale).format(Date())
    }

    private companion object {
        const val TAG = "ExtLockscreenSection"
        const val LOW_SENSOR = 0.2f
        val DATE_ID = R.id.keyguard_slice_view
        val BUTTON_IDS = listOf(R.id.start_button, R.id.end_button)
        val TIME_FILTER =
            IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
            }
    }
}

/** 锁屏上下两端的压暗，让盖在壁纸上的文字和按钮看得清。亮色壁纸不压。 */
private class EdgeShade : Drawable() {
    private val paint = Paint()
    private var tone = WallpaperTone.NORMAL
    private var lowSensor = false

    fun update(tone: WallpaperTone, lowSensor: Boolean, strength: Float) {
        if (this.tone != tone || this.lowSensor != lowSensor) {
            this.tone = tone
            this.lowSensor = lowSensor
            rebuild(bounds)
        }
        paint.alpha = (strength * 255).roundToInt()
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) = rebuild(bounds)

    private fun rebuild(bounds: Rect) {
        // 位置和不透明度取自效果图
        val stops =
            when {
                tone == WallpaperTone.BRIGHT || bounds.isEmpty -> null
                tone == WallpaperTone.BUSY ->
                    listOf(0f to 0.62f, 0.3f to 0.34f, 0.6f to 0.3f, 1f to 0.66f)
                lowSensor -> listOf(0.46f to 0f, 0.76f to 0.4f, 1f to 0.46f)
                else -> listOf(0.56f to 0f, 1f to 0.36f)
            }
        paint.shader =
            stops?.let {
                LinearGradient(
                    0f,
                    bounds.top.toFloat(),
                    0f,
                    bounds.bottom.toFloat(),
                    it.map { (_, alpha) ->
                            ColorUtils.setAlphaComponent(SHADE, (alpha * 255).roundToInt())
                        }
                        .toIntArray(),
                    it.map { (position, _) -> position }.toFloatArray(),
                    Shader.TileMode.CLAMP,
                )
            }
    }

    override fun draw(canvas: Canvas) {
        if (paint.shader != null && paint.alpha > 0) canvas.drawRect(bounds, paint)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val SHADE = 0xFF08121E.toInt()
    }
}
