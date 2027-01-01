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

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.ParcelFileDescriptor
import android.util.Log
import com.android.internal.colorextraction.ColorExtractor
import com.android.systemui.CoreStartable
import com.android.systemui.colorextraction.SysuiColorExtractor
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.settings.UserTracker
import java.io.InputStream
import javax.inject.Inject
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 壁纸变化时，判断锁屏壁纸是一般、很亮还是很花，结果放进 [LockscreenPalette]。 */
@SysUISingleton
class LockscreenWallpaperMonitor
@Inject
constructor(
    @Application private val scope: CoroutineScope,
    @Application private val context: Context,
    @Background private val backgroundDispatcher: CoroutineDispatcher,
    private val wallpaperManager: WallpaperManager,
    private val colorExtractor: SysuiColorExtractor,
    private val userTracker: UserTracker,
) : CoreStartable {
    override fun start() {
        scope.launch {
            changes().collectLatest {
                // 换壁纸时会连着通知几次
                delay(SETTLE_MILLIS)
                val hints =
                    colorExtractor.getWallpaperColors(WallpaperManager.FLAG_LOCK)?.colorHints ?: 0
                LockscreenPalette.wallpaper.value =
                    withContext(backgroundDispatcher) { inspect(userTracker.userId, hints) }
            }
        }
    }

    private fun changes() =
        callbackFlow {
                val colorListener = ColorExtractor.OnColorsChangedListener { _, _ -> trySend(Unit) }
                val userCallback =
                    object : UserTracker.Callback {
                        override fun onUserChanged(newUser: Int, userContext: Context) {
                            trySend(Unit)
                        }
                    }
                colorExtractor.addOnColorsChangedListener(colorListener)
                userTracker.addCallback(userCallback, backgroundDispatcher.asExecutor())
                trySend(Unit)
                awaitClose {
                    colorExtractor.removeOnColorsChangedListener(colorListener)
                    userTracker.removeCallback(userCallback)
                }
            }
            .conflate()

    private fun inspect(userId: Int, hints: Int): LockscreenWallpaper {
        val image =
            try {
                loadThumbnail(userId)
            } catch (e: Exception) {
                // 只影响颜色，读不到就按系统给的亮暗提示处理
                Log.w(TAG, "读取锁屏壁纸失败", e)
                null
            }
        if (image == null) {
            return when {
                hints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0 ->
                    LockscreenWallpaper(WallpaperTone.BRIGHT)
                hints and WallpaperColors.HINT_SUPPORTS_DARK_THEME != 0 ->
                    LockscreenWallpaper(clockLuma = 0f)
                else -> LockscreenWallpaper()
            }
        }
        val luma = image.luma()
        val clock = luma.rows(CLOCK_FROM, CLOCK_TO)
        val bottom = luma.rows(BOTTOM_FROM, 1f)
        val clockMean = clock.mean()
        val tone =
            when {
                clock.deviation(clockMean) > BUSY_DEVIATION -> WallpaperTone.BUSY
                clockMean > BRIGHT_LUMA && bottom.mean() > BRIGHT_LUMA -> WallpaperTone.BRIGHT
                else -> WallpaperTone.NORMAL
            }
        return LockscreenWallpaper(tone, clockMean)
    }

    /** 直接按小尺寸解码，不把整张壁纸读进内存。动态壁纸返回空。 */
    private fun loadThumbnail(userId: Int): Bitmap? {
        val hasLockWallpaper =
            wallpaperManager.getWallpaperIdForUser(WallpaperManager.FLAG_LOCK, userId) >= 0
        val which =
            if (hasLockWallpaper) WallpaperManager.FLAG_LOCK else WallpaperManager.FLAG_SYSTEM
        if (wallpaperManager.getWallpaperInfo(which, userId) != null) return null

        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // 只读尺寸时解码结果总是空，看 options 里的宽高
        open(which, userId)?.use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize =
            (minOf(options.outWidth, options.outHeight) / DECODE_SIZE).coerceAtLeast(1)
        val decoded =
            open(which, userId)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: return null
        return Bitmap.createScaledBitmap(decoded, COLUMNS, ROWS, /* filter= */ true)
    }

    /** 没换过壁纸时没有文件，读系统自带的那张。 */
    private fun open(which: Int, userId: Int): InputStream? =
        wallpaperManager.getWallpaperFile(which, userId)?.let {
            ParcelFileDescriptor.AutoCloseInputStream(it)
        } ?: WallpaperManager.openDefaultWallpaper(context, which)

    private fun Bitmap.luma(): FloatArray {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return FloatArray(pixels.size) {
            val color = pixels[it]
            (0.2126f * Color.red(color) +
                0.7152f * Color.green(color) +
                0.0722f * Color.blue(color)) / 255f
        }
    }

    private fun FloatArray.rows(from: Float, to: Float): FloatArray =
        copyOfRange((ROWS * from).toInt() * COLUMNS, (ROWS * to).toInt() * COLUMNS)

    private fun FloatArray.mean(): Float = average().toFloat()

    private fun FloatArray.deviation(mean: Float): Float =
        sqrt(map { (it - mean) * (it - mean) }.average()).toFloat()

    private companion object {
        const val TAG = "ExtLockscreenWallpaper"
        const val SETTLE_MILLIS = 300L
        const val DECODE_SIZE = 96
        const val COLUMNS = 24
        const val ROWS = 48
        /** 日期和时钟所在的高度范围。 */
        const val CLOCK_FROM = 0.06f
        const val CLOCK_TO = 0.3f
        const val BOTTOM_FROM = 0.8f
        const val BUSY_DEVIATION = 0.17f
        const val BRIGHT_LUMA = 0.72f
    }
}
