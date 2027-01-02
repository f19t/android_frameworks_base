/*
 * Copyright (C) 2027 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.app.ActivityManager
import android.app.Notification
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import android.util.LruCache
import androidx.compose.ui.graphics.toArgb
import kotlin.math.roundToInt

/**
 * 通知里的应用图标：圆角为边长三分之一的方形，与桌面图标一致，不用系统默认的圆形。
 *
 * 没有桌面图标的系统组件改用通知小图标加同色方底。结果缓存成位图，滚动时不重复生成。
 */
internal object AppTiles {
    private const val SIZE_DP = 40
    private const val ICON_SCALE = 0.6f
    private val cache = LruCache<String, Bitmap>(48)

    /** 发给所有用户的系统通知，用户编号是 -1，不能直接拿去查锁屏状态或取图标。 */
    fun userId(sbn: StatusBarNotification): Int =
        sbn.user.identifier.let { if (it < 0) ActivityManager.getCurrentUser() else it }

    private fun key(context: Context, sbn: StatusBarNotification): String {
        val n = sbn.notification
        // 通知每次更新都会带来新的 Icon 对象，资源图标按编号识别，才能用上缓存
        val small = n.smallIcon
        val icon = if (small?.type == Icon.TYPE_RESOURCE) small.resId else System.identityHashCode(small)
        return "${sbn.packageName}:${userId(sbn)}:${context.resources.displayMetrics.densityDpi}" +
            ":${n.color}:$icon"
    }

    fun cached(context: Context, sbn: StatusBarNotification): Drawable? =
        cache.get(key(context, sbn))?.let { BitmapDrawable(context.resources, it) }

    private val labels = LruCache<String, String>(48)

    /** 应用名。第一次会访问 PackageManager，之后从缓存取。 */
    fun label(context: Context, sbn: StatusBarNotification): String {
        val id = "${sbn.packageName}:${userId(sbn)}:${context.resources.configuration.locales}"
        labels.get(id)?.let { return it }
        val pm = context.createContextAsUser(UserHandle.of(userId(sbn)), 0).packageManager
        val name =
            runCatching { pm.getApplicationInfo(sbn.packageName, 0).loadLabel(pm).toString() }
                .getOrDefault(sbn.packageName)
        labels.put(id, name)
        return name
    }

    /** 会访问 PackageManager，只能在后台线程调用。取不到时返回 null，由调用处决定怎么办。 */
    fun load(context: Context, sbn: StatusBarNotification): Drawable? {
        cached(context, sbn)?.let { return it }
        val bitmap = runCatching { render(context, sbn) }.getOrNull() ?: return null
        cache.put(key(context, sbn), bitmap)
        return BitmapDrawable(context.resources, bitmap)
    }

    private fun render(context: Context, sbn: StatusBarNotification): Bitmap? {
        val user = UserHandle.of(userId(sbn))
        val pm = context.createContextAsUser(user, 0).packageManager
        val info = runCatching { pm.getApplicationInfo(sbn.packageName, 0) }.getOrNull()
        val n = sbn.notification
        val small =
            info == null ||
                n.extras.getBoolean(Notification.EXTRA_PREFER_SMALL_ICON) ||
                (info.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
                    pm.getLaunchIntentForPackage(sbn.packageName, true) == null)
        val size = (SIZE_DP * context.resources.displayMetrics.density).roundToInt()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val saved = canvas.save()
        val radius = size / 3f
        canvas.clipPath(
            Path().apply {
                addRoundRect(0f, 0f, size.toFloat(), size.toFloat(), radius, radius, Path.Direction.CW)
            }
        )
        if (small) {
            val glyph = n.smallIcon?.loadDrawableAsUser(context, user.identifier) ?: return null
            val tint = n.color
            canvas.drawColor(
                if (tint == Notification.COLOR_DEFAULT) {
                    NotificationStyle.colors(context).iconOff.toArgb()
                } else {
                    tint or Color.BLACK
                }
            )
            val inset = (size * (1f - ICON_SCALE) / 2f).roundToInt()
            glyph.mutate().setTint(Color.WHITE)
            glyph.setBounds(inset, inset, size - inset, size - inset)
            glyph.draw(canvas)
        } else {
            val icon = pm.getApplicationIcon(info!!)
            if (icon is AdaptiveIconDrawable) {
                // 图层比可见区域大一半，自己裁切就不会带上系统的圆形遮罩
                val extra = (size * AdaptiveIconDrawable.getExtraInsetFraction()).roundToInt()
                for (layer in listOf(icon.background, icon.foreground)) {
                    layer?.setBounds(-extra, -extra, size + extra, size + extra)
                    layer?.draw(canvas)
                }
            } else {
                icon.setBounds(0, 0, size, size)
                icon.draw(canvas)
            }
        }
        canvas.restoreToCount(saved)
        if (user.identifier == ActivityManager.getCurrentUser()) return bitmap
        // 工作资料和应用分身的角标叠在最上面，不能被圆角裁掉
        val badged = pm.getUserBadgedIcon(BitmapDrawable(context.resources, bitmap), user)
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
            badged.setBounds(0, 0, size, size)
            badged.draw(Canvas(it))
        }
    }
}
