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
import android.graphics.Canvas
import android.graphics.Paint
import android.icu.util.TimeZone as IcuTimeZone
import android.text.format.DateFormat
import android.view.View
import androidx.constraintlayout.widget.ConstraintSet
import androidx.constraintlayout.widget.ConstraintSet.BOTTOM
import androidx.constraintlayout.widget.ConstraintSet.END
import androidx.constraintlayout.widget.ConstraintSet.PARENT_ID
import androidx.constraintlayout.widget.ConstraintSet.START
import androidx.constraintlayout.widget.ConstraintSet.TOP
import androidx.constraintlayout.widget.ConstraintSet.WRAP_CONTENT
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.android.internal.graphics.ColorUtils
import com.android.systemui.customization.clocks.view.DefaultClockFaceLayout
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.plugins.keyguard.VRect
import com.android.systemui.plugins.keyguard.data.model.AlarmData
import com.android.systemui.plugins.keyguard.data.model.WeatherData
import com.android.systemui.plugins.keyguard.data.model.ZenData
import com.android.systemui.plugins.keyguard.ui.clocks.ClockAnimations
import com.android.systemui.plugins.keyguard.ui.clocks.ClockAxisStyle
import com.android.systemui.plugins.keyguard.ui.clocks.ClockConfig
import com.android.systemui.plugins.keyguard.ui.clocks.ClockController
import com.android.systemui.plugins.keyguard.ui.clocks.ClockEventListeners
import com.android.systemui.plugins.keyguard.ui.clocks.ClockEvents
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFaceConfig
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFaceController
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFaceEvents
import com.android.systemui.plugins.keyguard.ui.clocks.ClockPositionAnimationArgs
import com.android.systemui.plugins.keyguard.ui.clocks.ClockPreviewConfig
import com.android.systemui.plugins.keyguard.ui.clocks.ClockProvider
import com.android.systemui.plugins.keyguard.ui.clocks.ClockSettings
import com.android.systemui.plugins.keyguard.ui.clocks.ClockViewIds
import com.android.systemui.plugins.keyguard.ui.clocks.ThemeConfig
import com.android.systemui.plugins.keyguard.ui.clocks.TimeFormatKind
import java.io.PrintWriter
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil

/**
 * 把系统的默认时钟换成自己画的时钟。
 *
 * 系统自带的时钟只有默认和它的旧编号，所以两个都换；插件提供的其他时钟不经过这里。
 */
class StrokeClockProvider(private val base: ClockProvider) : ClockProvider by base {
    override fun createClock(ctx: Context, settings: ClockSettings): ClockController =
        StrokeClockController(ctx, settings)
}

private class StrokeClockController(context: Context, settings: ClockSettings) : ClockController {
    override val smallClock = StrokeClockFace(context, settings, large = false)
    override val largeClock = StrokeClockFace(context, settings, large = true)

    private val clockId = settings.clockId ?: DEFAULT_ID
    override val config = ClockConfig(clockId, NAME, NAME)
    override val eventListeners = ClockEventListeners()

    override val events =
        object : ClockEvents {
            override fun onTimeZoneChanged(timeZone: IcuTimeZone) = eachView {
                it.timeZone = TimeZone.getTimeZone(timeZone.id)
            }

            override fun onTimeFormatChanged(formatKind: TimeFormatKind) = eachView {
                it.is24Hour = formatKind == TimeFormatKind.FULL_DAY
            }

            override fun onLocaleChanged(locale: Locale) = eachView { it.updateTime() }

            override fun onWeatherDataChanged(data: WeatherData) {}

            override fun onAlarmDataChanged(data: AlarmData) {}

            override fun onZenDataChanged(data: ZenData) {}
        }

    override fun initialize(isDarkTheme: Boolean, dozeFraction: Float, foldFraction: Float) {
        for (face in listOf(smallClock, largeClock)) {
            face.events.onThemeChanged(face.theme.copy(isDarkTheme = isDarkTheme))
            face.animations.doze(dozeFraction)
            face.events.onTimeTick()
        }
    }

    override fun dump(pw: PrintWriter) {
        pw.println("StrokeClock wallpaper=${LockscreenPalette.wallpaper.value}")
    }

    private fun eachView(action: (StrokeClockView) -> Unit) {
        action(smallClock.view)
        action(largeClock.view)
    }

    private companion object {
        const val DEFAULT_ID = "DEFAULT"
        const val NAME = "Stroke"
    }
}

private class StrokeClockFace(context: Context, settings: ClockSettings, large: Boolean) :
    ClockFaceController {
    override val view =
        StrokeClockView(context, large).apply {
            id =
                if (large) ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE
                else ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL
            seedColor = settings.seedColor
        }
    override val layout = StrokeClockLayout(view)
    override val config = ClockFaceConfig()
    override var theme = ThemeConfig(isDarkTheme = true, settings.seedColor)

    override val events =
        object : ClockFaceEvents {
            override fun onTimeTick() = view.updateTime()

            override fun onThemeChanged(theme: ThemeConfig) {
                this@StrokeClockFace.theme = theme
                view.seedColor = theme.seedColor
                view.isDarkTheme = theme.isDarkTheme
            }

            override fun onFontSettingChanged(fontSizePx: Float) {}

            override fun onTargetRegionChanged(targetRegion: VRect) {}

            override fun onSecondaryDisplayChanged(onSecondaryDisplay: Boolean) {}
        }

    override val animations =
        object : ClockAnimations {
            override fun enter() {}

            override fun doze(fraction: Float) {
                view.dozeFraction = fraction
            }

            override fun fold(fraction: Float) {}

            override fun charge() {}

            override fun onPositionAnimated(anim: ClockPositionAnimationArgs) {}

            override fun onPickerCarouselSwiping(swipingFraction: Float) {}

            override fun onFidgetTap(x: Float, y: Float) {}

            override fun onFontAxesChanged(style: ClockAxisStyle) {}
        }
}

/** 大小两种时钟的顶端相同，都居中。系统先按自己的位置排好，再调用这里覆盖。 */
private class StrokeClockLayout(private val clock: StrokeClockView) :
    DefaultClockFaceLayout(clock) {
    override fun applyConstraints(constraints: ConstraintSet): ConstraintSet =
        constraints.apply { place(this) }

    override fun applyPreviewConstraints(
        clockPreviewConfig: ClockPreviewConfig,
        constraints: ConstraintSet,
    ): ConstraintSet = constraints.apply { place(this) }

    private fun place(constraints: ConstraintSet) {
        val id = clock.id
        constraints.apply {
            clear(id, BOTTOM)
            connect(id, START, PARENT_ID, START, 0)
            connect(id, END, PARENT_ID, END, 0)
            connect(id, TOP, PARENT_ID, TOP, LockscreenMetrics(clock.context).clockTop)
            constrainWidth(id, WRAP_CONTENT)
            constrainHeight(id, WRAP_CONTENT)
        }
    }
}

private class StrokeClockView(context: Context, private val large: Boolean) : View(context) {
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    private var text = ""
    private var strokes = StrokeDigits.layout(text)

    var timeZone: TimeZone = TimeZone.getDefault()
        set(value) {
            field = value
            updateTime()
        }

    var is24Hour = DateFormat.is24HourFormat(context)
        set(value) {
            field = value
            updateTime()
        }

    var seedColor: Int? = null
        set(value) {
            field = value
            invalidate()
        }

    var isDarkTheme = true
        set(value) {
            field = value
            invalidate()
        }

    var dozeFraction = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        updateTime()
        // 壁纸选择器预览时钟时，系统在后台线程创建它
        repeatWhenAttached(assertOnMainThread = false) {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                LockscreenPalette.changes.collect { invalidate() }
            }
        }
    }

    fun updateTime() {
        val calendar = Calendar.getInstance(timeZone)
        val minute = calendar.get(Calendar.MINUTE)
        val newText =
            if (is24Hour) {
                String.format(Locale.ROOT, "%02d:%02d", calendar.get(Calendar.HOUR_OF_DAY), minute)
            } else {
                val hour = calendar.get(Calendar.HOUR).let { if (it == 0) 12 else it }
                String.format(Locale.ROOT, "%d:%02d", hour, minute)
            }
        contentDescription =
            DateFormat.getTimeFormat(context)
                .apply { timeZone = this@StrokeClockView.timeZone }
                .format(calendar.time)
        if (newText == text) return
        text = newText
        strokes = StrokeDigits.layout(text)
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = LockscreenMetrics(context).clockHeight(large)
        val scale = height / StrokeDigits.BOX
        val width = ceil((strokes.width + 2 * StrokeDigits.MARGIN) * scale).toInt()
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        if (height == 0) return
        val scale = height / StrokeDigits.BOX
        val awakeStroke = if (large) STROKE_LARGE else STROKE_SMALL
        val stroke = awakeStroke + (STROKE_AOD - awakeStroke) * dozeFraction
        val awakeColor = seedColor ?: LockscreenPalette.clock(context, isDarkTheme)
        paint.color =
            ColorUtils.blendARGB(awakeColor, LockscreenPalette.AOD, dozeFraction.coerceIn(0f, 1f))

        canvas.save()
        canvas.scale(scale, scale)
        canvas.translate(StrokeDigits.MARGIN, StrokeDigits.MARGIN)
        paint.strokeWidth = stroke
        canvas.drawPath(strokes.digits, paint)
        paint.strokeWidth = stroke * DOT_SCALE
        for ((x, y) in strokes.dots) canvas.drawPoint(x, y, paint)
        canvas.restore()
    }

    /** 线宽，以数字高 100 份为单位。 */
    private companion object {
        const val STROKE_LARGE = 9.6f
        const val STROKE_SMALL = 10.4f
        const val STROKE_AOD = 5f
        const val DOT_SCALE = 1.22f
    }
}
