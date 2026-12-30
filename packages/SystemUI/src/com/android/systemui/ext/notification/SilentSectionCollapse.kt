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

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.ExpandableView
import com.android.systemui.statusbar.notification.stack.AmbientState
import com.android.systemui.statusbar.notification.stack.BUCKET_SILENT
import com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout
import com.android.systemui.statusbar.notification.stack.SectionHeaderView

/**
 * 静音通知默认折叠成单行 54dp 卡片（“N 条静音通知” + 最多 3 个应用图标），点击展开/收起。
 *
 * 严格做脏检查与图标 LRU 缓存，避免在 120Hz resetViewStates 热路径中触发重排或 PackageManager IPC。
 */
object SilentSectionCollapse {
    private const val MODE_NATIVE = 0
    private const val MODE_COLLAPSED = 1
    private const val MODE_EXPANDED = 2
    private const val MAX_PREVIEW_ICONS = 3

    private class HeaderSnapshot(
        val originalHeight: Int,
        val originalPaddingLeft: Int,
        val originalPaddingTop: Int,
        val originalPaddingRight: Int,
        val originalPaddingBottom: Int,
        val contentHeight: Int,
        val contentGravity: Int,
        val contentBackground: Drawable?,
        val contentPaddingLeft: Int,
        val contentPaddingTop: Int,
        val contentPaddingRight: Int,
        val contentPaddingBottom: Int,
        val labelText: CharSequence?,
        val labelTextSizePx: Float,
        val labelTypeface: Typeface?,
        val labelTextColors: ColorStateList?,
        var desiredClearVisible: Boolean = false,
        var mode: Int = MODE_NATIVE,
        var lastCount: Int = -1,
        var lastPackageSig: String = "",
        var lastNight: Boolean = false,
    )

    @JvmStatic
    @Volatile
    var expanded: Boolean = false
        private set

    private val iconCache = LruCache<String, Drawable>(24)

    @JvmStatic
    fun resetOnShadeClosed() {
        expanded = false
    }

    @JvmStatic
    fun markSilentHeader(view: SectionHeaderView?) {
        view?.setTag(R.id.ext_silent_header_tag, true)
    }

    @JvmStatic
    fun isStyledCollapsed(view: View?): Boolean {
        val snap = view?.getTag(R.id.ext_silent_section_snapshot) as? HeaderSnapshot ?: return false
        return NotificationStyle.enabled && snap.mode == MODE_COLLAPSED
    }

    @JvmStatic
    fun processVisibleChildren(
        hostView: ViewGroup,
        visibleChildren: MutableList<ExpandableView>,
        ambientState: AmbientState,
    ) {
        val silentHeader =
            visibleChildren.firstOrNull { isSilentHeader(it) } as? SectionHeaderView ?: return

        if (!NotificationStyle.enabled || ambientState.isOnKeyguard) {
            restoreHeader(silentHeader)
            return
        }

        val silentRows = ArrayList<ExpandableNotificationRow>()
        for (i in visibleChildren.indices) {
            val child = visibleChildren[i]
            if (isCollapsibleSilentRow(child)) {
                silentRows.add(child as ExpandableNotificationRow)
            }
        }

        if (silentRows.isEmpty()) {
            restoreHeader(silentHeader)
            return
        }

        if (!expanded) {
            val anchorY = silentHeader.translationY
            for (i in silentRows.indices) {
                val row = silentRows[i]
                visibleChildren.remove(row)
                val rs = row.viewState
                if (rs != null) {
                    rs.hidden = true
                    rs.setAlpha(0f, "ext_silent_collapsed")
                    rs.height = 0
                    rs.setYTranslation(anchorY, "ext_silent_collapsed")
                }
            }
            applyCollapsedCard(silentHeader, silentRows, hostView)
        } else {
            applyExpandedHeader(silentHeader, silentRows.size, hostView)
        }
    }

    private fun isSilentHeader(view: View?): Boolean =
        view is SectionHeaderView && view.getTag(R.id.ext_silent_header_tag) == true

    private fun isCollapsibleSilentRow(view: View): Boolean {
        if (view !is ExpandableNotificationRow) return false
        if (view.visibility == View.GONE) return false
        if (view.isPinned || view.isHeadsUp || view.isHeadsUpAnimatingAway || view.showingPulsing()) {
            return false
        }
        val activeReply = view.showingLayout?.activeRemoteInputText
        if (activeReply != null) return false
        val bucket = view.entryAdapter?.sectionBucket ?: return false
        return bucket == BUCKET_SILENT
    }

    private fun ensureSnapshot(header: SectionHeaderView): HeaderSnapshot? {
        val existing = header.getTag(R.id.ext_silent_section_snapshot) as? HeaderSnapshot
        if (existing != null) return existing
        val content = header.findViewById<ViewGroup>(R.id.content) ?: return null
        val label = header.findViewById<TextView>(R.id.header_label) ?: return null
        val clearBtn = header.findViewById<View>(R.id.btn_clear_all)
        val contentLp = content.layoutParams as? FrameLayout.LayoutParams
        return HeaderSnapshot(
                originalHeight = header.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT,
                originalPaddingLeft = header.paddingLeft,
                originalPaddingTop = header.paddingTop,
                originalPaddingRight = header.paddingRight,
                originalPaddingBottom = header.paddingBottom,
                contentHeight = contentLp?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT,
                contentGravity = contentLp?.gravity ?: Gravity.BOTTOM,
                contentBackground = content.background,
                contentPaddingLeft = content.paddingLeft,
                contentPaddingTop = content.paddingTop,
                contentPaddingRight = content.paddingRight,
                contentPaddingBottom = content.paddingBottom,
                labelText = label.text,
                labelTextSizePx = label.textSize,
                labelTypeface = label.typeface,
                labelTextColors = label.textColors,
                desiredClearVisible = clearBtn?.visibility == View.VISIBLE,
            )
            .also { header.setTag(R.id.ext_silent_section_snapshot, it) }
    }

    private fun applyCollapsedCard(
        header: SectionHeaderView,
        silentRows: List<ExpandableNotificationRow>,
        hostView: ViewGroup,
    ) {
        val snap = ensureSnapshot(header) ?: return
        val ctx = header.context
        val night = NotificationStyle.isNight(ctx)

        val uniqueKeys = ArrayList<Pair<String, Int>>(MAX_PREVIEW_ICONS)
        val seenPkgs = HashSet<String>(MAX_PREVIEW_ICONS * 2)
        for (row in silentRows) {
            val sbn = row.entryAdapter?.sbn ?: continue
            val pkg = sbn.packageName ?: continue
            if (seenPkgs.add(pkg)) {
                uniqueKeys.add(pkg to sbn.user.identifier)
                if (uniqueKeys.size >= MAX_PREVIEW_ICONS) break
            }
        }
        val pkgSig = uniqueKeys.joinToString(",") { "${it.first}:${it.second}" }
        val count = silentRows.size

        if (
            snap.mode == MODE_COLLAPSED &&
                snap.lastCount == count &&
                snap.lastPackageSig == pkgSig &&
                snap.lastNight == night
        ) {
            return
        }

        val content = header.findViewById<ViewGroup>(R.id.content) ?: return
        val label = header.findViewById<TextView>(R.id.header_label) ?: return
        val clearBtn = header.findViewById<View>(R.id.btn_clear_all)
        val density = ctx.resources.displayMetrics.density
        val cardHeightPx = (54f * density).toInt()
        val innerPadPx = (14f * density).toInt()
        val cornerPx = 20f * density
        val textColor = NotificationStyle.textColor(ctx)

        if (clearBtn != null) {
            if (snap.mode == MODE_NATIVE) {
                snap.desiredClearVisible = clearBtn.visibility == View.VISIBLE
            }
            clearBtn.visibility = View.GONE
        }

        header.setPadding(0, 0, 0, 0)
        val headerLp = header.layoutParams
        if (headerLp != null && headerLp.height != cardHeightPx) {
            headerLp.height = cardHeightPx
            header.layoutParams = headerLp
        }

        val contentLp = content.layoutParams as? FrameLayout.LayoutParams
        if (contentLp != null) {
            contentLp.height = cardHeightPx
            contentLp.gravity = Gravity.CENTER_VERTICAL
            content.layoutParams = contentLp
        }
        val bg =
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
        content.background =
            RippleDrawable(ColorStateList.valueOf(NotificationStyle.glassFillColor(ctx)), bg, mask)
        content.setPadding(innerPadPx, 0, innerPadPx, 0)

        label.text = ctx.getString(R.string.ext_silent_notifications_count, count)
        label.setTextColor(textColor)
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        label.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        val iconStrip = ensureIconStrip(content, ctx, density)
        iconStrip.removeAllViews()
        val iconSizePx = (22f * density).toInt()
        val iconGapPx = (6f * density).toInt()
        val pm = ctx.packageManager
        for (idx in uniqueKeys.indices) {
            val (pkg, userId) = uniqueKeys[idx]
            val drawable = loadCachedAppIcon(pm, pkg, userId) ?: continue
            val iv =
                ImageView(ctx).apply {
                    setImageDrawable(drawable)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
            val lp = LinearLayout.LayoutParams(iconSizePx, iconSizePx)
            if (idx > 0) lp.marginStart = iconGapPx
            iconStrip.addView(iv, lp)
        }
        iconStrip.visibility = if (iconStrip.childCount > 0) View.VISIBLE else View.GONE

        val chevron = ensureChevron(content, ctx, density)
        chevron.setTextColor(NotificationStyle.secondaryTextColor(ctx))
        chevron.rotation = 0f
        chevron.visibility = View.VISIBLE

        val toggleExpand =
            View.OnClickListener { v ->
                expanded = true
                ExtHaptics.click(v)
                (hostView as? NotificationStackScrollLayout)?.onExtSilentCollapseChanged()
            }
        content.setOnClickListener(toggleExpand)
        label.setOnClickListener(toggleExpand)
        iconStrip.setOnClickListener(toggleExpand)
        chevron.setOnClickListener(toggleExpand)

        snap.mode = MODE_COLLAPSED
        snap.lastCount = count
        snap.lastPackageSig = pkgSig
        snap.lastNight = night
    }

    private fun applyExpandedHeader(
        header: SectionHeaderView,
        count: Int,
        hostView: ViewGroup,
    ) {
        val snap = ensureSnapshot(header) ?: return
        val ctx = header.context
        val night = NotificationStyle.isNight(ctx)

        if (snap.mode == MODE_EXPANDED && snap.lastCount == count && snap.lastNight == night) {
            return
        }

        val content = header.findViewById<ViewGroup>(R.id.content) ?: return
        val label = header.findViewById<TextView>(R.id.header_label) ?: return
        val clearBtn = header.findViewById<View>(R.id.btn_clear_all)
        val textColor = NotificationStyle.textColor(ctx)
        val accentColor = NotificationStyle.accentColor(ctx)

        header.setPadding(0, 0, 0, 0)
        val headerLp = header.layoutParams
        if (headerLp != null && headerLp.height != snap.originalHeight) {
            headerLp.height = snap.originalHeight
            header.layoutParams = headerLp
        }

        val contentLp = content.layoutParams as? FrameLayout.LayoutParams
        if (contentLp != null) {
            contentLp.height = snap.contentHeight
            contentLp.gravity = snap.contentGravity
            content.layoutParams = contentLp
        }
        content.background = snap.contentBackground
        content.setPadding(
            snap.contentPaddingLeft,
            snap.contentPaddingTop,
            snap.contentPaddingRight,
            snap.contentPaddingBottom,
        )

        val titleText = ctx.getString(R.string.ext_silent_notifications_title)
        val collapseText = ctx.getString(R.string.ext_silent_notifications_collapse)
        val separator = " · "
        val fullText = "$titleText$separator$collapseText"
        val spannable =
            SpannableString(fullText).apply {
                val start = titleText.length + separator.length
                setSpan(
                    ForegroundColorSpan(accentColor),
                    start,
                    fullText.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        label.text = spannable
        label.setTextColor(textColor)
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, snap.labelTextSizePx)
        label.typeface = snap.labelTypeface

        content.findViewById<View>(R.id.ext_silent_icon_strip)?.visibility = View.GONE
        val chevron = ensureChevron(content, ctx, ctx.resources.displayMetrics.density)
        chevron.setTextColor(accentColor)
        chevron.rotation = 270f
        chevron.visibility = View.VISIBLE
        if (clearBtn != null) {
            clearBtn.visibility = if (snap.desiredClearVisible) View.VISIBLE else View.GONE
        }

        val collapseListener =
            View.OnClickListener { v ->
                expanded = false
                ExtHaptics.click(v)
                (hostView as? NotificationStackScrollLayout)?.onExtSilentCollapseChanged()
            }
        content.setOnClickListener(collapseListener)
        label.setOnClickListener(collapseListener)
        chevron.setOnClickListener(collapseListener)

        snap.mode = MODE_EXPANDED
        snap.lastCount = count
        snap.lastPackageSig = ""
        snap.lastNight = night
    }

    private fun restoreHeader(header: SectionHeaderView) {
        val snap = header.getTag(R.id.ext_silent_section_snapshot) as? HeaderSnapshot ?: return
        if (snap.mode == MODE_NATIVE) return

        val content = header.findViewById<ViewGroup>(R.id.content)
        val label = header.findViewById<TextView>(R.id.header_label)
        val clearBtn = header.findViewById<View>(R.id.btn_clear_all)

        header.setPadding(
            snap.originalPaddingLeft,
            snap.originalPaddingTop,
            snap.originalPaddingRight,
            snap.originalPaddingBottom,
        )
        val headerLp = header.layoutParams
        if (headerLp != null && headerLp.height != snap.originalHeight) {
            headerLp.height = snap.originalHeight
            header.layoutParams = headerLp
        }

        if (content != null) {
            val contentLp = content.layoutParams as? FrameLayout.LayoutParams
            if (contentLp != null) {
                contentLp.height = snap.contentHeight
                contentLp.gravity = snap.contentGravity
                content.layoutParams = contentLp
            }
            content.background = snap.contentBackground
            content.setPadding(
                snap.contentPaddingLeft,
                snap.contentPaddingTop,
                snap.contentPaddingRight,
                snap.contentPaddingBottom,
            )
            content.setOnClickListener(null)
            content.findViewById<View>(R.id.ext_silent_icon_strip)?.visibility = View.GONE
            content.findViewById<View>(R.id.ext_silent_chevron)?.visibility = View.GONE
        }

        if (label != null) {
            label.text = snap.labelText
            label.setTextSize(TypedValue.COMPLEX_UNIT_PX, snap.labelTextSizePx)
            label.typeface = snap.labelTypeface
            if (snap.labelTextColors != null) {
                label.setTextColor(snap.labelTextColors)
            }
        }
        if (clearBtn != null) {
            clearBtn.visibility = if (snap.desiredClearVisible) View.VISIBLE else View.GONE
        }
        header.restoreOriginalHeaderClickListener()

        snap.mode = MODE_NATIVE
        snap.lastCount = -1
        snap.lastPackageSig = ""
    }

    private fun ensureIconStrip(
        content: ViewGroup,
        ctx: Context,
        density: Float,
    ): LinearLayout {
        val existing = content.findViewById<LinearLayout>(R.id.ext_silent_icon_strip)
        if (existing != null) return existing
        return LinearLayout(ctx)
            .apply {
                id = R.id.ext_silent_icon_strip
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            .also { strip ->
                val lp =
                    LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                        .apply {
                            marginStart = (10f * density).toInt()
                            marginEnd = (6f * density).toInt()
                        }
                val clearBtn = content.findViewById<View>(R.id.btn_clear_all)
                val insertIndex = if (clearBtn != null) content.indexOfChild(clearBtn) else content.childCount
                content.addView(strip, insertIndex.coerceAtLeast(0), lp)
            }
    }

    private fun ensureChevron(
        content: ViewGroup,
        ctx: Context,
        density: Float,
    ): TextView {
        val existing = content.findViewById<TextView>(R.id.ext_silent_chevron)
        if (existing != null) return existing
        return TextView(ctx)
            .apply {
                id = R.id.ext_silent_chevron
                text = "›"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTextColor(NotificationStyle.secondaryTextColor(ctx))
                gravity = Gravity.CENTER
                includeFontPadding = false
            }
            .also { view ->
                val lp =
                    LinearLayout.LayoutParams(
                        (18f * density).toInt(),
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                val clearBtn = content.findViewById<View>(R.id.btn_clear_all)
                val insertIndex = if (clearBtn != null) content.indexOfChild(clearBtn) else content.childCount
                content.addView(view, insertIndex.coerceAtLeast(0), lp)
            }
    }

    private fun loadCachedAppIcon(pm: PackageManager, pkg: String, userId: Int): Drawable? {
        val key = "$pkg:$userId"
        iconCache.get(key)?.let { return it }
        return try {
            val icon = pm.getApplicationIcon(pkg)
            iconCache.put(key, icon)
            icon
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }
}
