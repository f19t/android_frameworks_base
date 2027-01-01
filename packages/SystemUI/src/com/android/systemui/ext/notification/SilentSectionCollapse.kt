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
        var lastPackageSig: Int = 0,
        var lastNight: Boolean = false,
    )

    @JvmStatic
    @Volatile
    var expanded: Boolean = false
        private set

    private var otherExpanded = false
    // Scratch storage only. The frame loop is main-thread only and never retains rows.
    private val rows = ArrayList<ExpandableNotificationRow>()
    private val iconCache = LruCache<String, Drawable.ConstantState>(24)

    @JvmStatic
    fun resetOnShadeClosed() {
        otherExpanded = false
        ShadeActions.close()
        expanded = false
    }

    @JvmStatic
    fun markSilentHeader(view: SectionHeaderView?) {
        view?.setTag(R.id.ext_silent_header_tag, true)
    }

    @JvmStatic
    fun deferClearButton(view: View, enabled: Boolean): Boolean {
        val snap = view.getTag(R.id.ext_silent_section_snapshot) as? HeaderSnapshot ?: return false
        // The pipeline may change clearability while this button is hidden.
        snap.desiredClearVisible = enabled
        return snap.mode == MODE_COLLAPSED
    }

    @JvmStatic
    fun processVisibleChildren(
        hostView: ViewGroup,
        visibleChildren: MutableList<ExpandableView>,
        ambientState: AmbientState,
    ) {
        val other = visibleChildren.firstOrNull { it.getTag(R.id.ext_other_header) == true }
        val silent = visibleChildren.firstOrNull { it.getTag(R.id.ext_silent_header_tag) == true }
        if (other is SectionHeaderView) {
            update(hostView, visibleChildren, ambientState, other, true, otherExpanded)
        }
        if (silent is SectionHeaderView) {
            update(hostView, visibleChildren, ambientState, silent, false, expanded)
        }
    }

    private fun update(
        host: ViewGroup,
        children: MutableList<ExpandableView>,
        ambient: AmbientState,
        header: SectionHeaderView,
        other: Boolean,
        open: Boolean,
    ) {
        if (ambient.isOnKeyguard) {
            restoreHeader(header)
            return
        }
        // Compact in one pass. Repeated remove(row) made long feeds quadratic.
        var kept = 0
        for (i in children.indices) {
            val child = children[i]
            if (child is ExpandableNotificationRow && belongs(child, other)) {
                rows.add(child)
                if (!open) {
                    child.viewState?.apply {
                        hidden = true
                        scaleX = 1f
                        scaleY = 1f
                        setAlpha(0f, "fold section")
                        height = 0
                        setYTranslation(header.translationY, "fold section")
                    }
                    continue
                }
            }
            if (i != kept) children[kept] = child
            kept++
        }
        while (children.size > kept) children.removeAt(children.lastIndex)
        when {
            rows.isEmpty() -> restoreHeader(header)
            open -> applyExpandedHeader(header, rows.size, host, other)
            else -> applyCollapsedCard(header, rows, host, other)
        }
        rows.clear()
    }

    fun hidden(view: ExpandableView, hasOther: Boolean, hasSilent: Boolean): Boolean =
        view is ExpandableNotificationRow &&
            ((hasOther && !otherExpanded && belongs(view, true)) ||
                (hasSilent && !expanded && belongs(view, false)))

    private fun belongs(view: ExpandableNotificationRow, other: Boolean): Boolean {
        val adapter = view.entryAdapter ?: return false
        val matches = if (other) adapter.isInOtherSection else adapter.sectionBucket == BUCKET_SILENT
        if (!matches) return false
        return view.visibility != View.GONE && !view.isPinned && !view.isHeadsUp &&
            !view.isHeadsUpAnimatingAway && !view.showingPulsing() && !view.areGutsExposed() &&
            view.showingLayout?.activeRemoteInputText == null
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
        other: Boolean,
    ) {
        val snap = ensureSnapshot(header) ?: return
        val ctx = header.context
        val night = NotificationStyle.isNight(ctx)

        val count = silentRows.size
        var pkgSig = 1
        for (i in silentRows.indices) {
            val sbn = silentRows[i].entryAdapter?.sbn ?: continue
            pkgSig = 31 * pkgSig + sbn.uid
            pkgSig = 31 * pkgSig + sbn.packageName.hashCode()
        }
        if (snap.mode == MODE_COLLAPSED && snap.lastCount == count &&
            snap.lastPackageSig == pkgSig && snap.lastNight == night) return

        val uniqueKeys = ArrayList<Pair<String, Int>>(MAX_PREVIEW_ICONS)
        for (row in silentRows) {
            val sbn = row.entryAdapter?.sbn ?: continue
            val pkg = sbn.packageName ?: continue
            val identity = pkg to sbn.user.identifier
            if (identity !in uniqueKeys) {
                uniqueKeys.add(identity)
                if (uniqueKeys.size >= MAX_PREVIEW_ICONS) break
            }
        }
        val content = header.findViewById<ViewGroup>(R.id.content) ?: return
        val label = header.findViewById<TextView>(R.id.header_label) ?: return
        val clearBtn = header.findViewById<View>(R.id.btn_clear_all)
        val density = ctx.resources.displayMetrics.density
        val scale = ctx.resources.configuration.fontScale
        val cardHeightPx = (maxOf(54f, 26f + 21f * scale) * density).toInt()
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

        label.text = ctx.getString(if (other) R.string.ext_other_count else R.string.ext_silent_notifications_count, count)
        label.maxLines = 1
        label.ellipsize = android.text.TextUtils.TruncateAt.END
        label.setTextColor(textColor)
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        label.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        val iconStrip = ensureIconStrip(content, ctx, density)
        iconStrip.removeAllViews()
        val iconSizePx = (22f * density).toInt()
        val iconGapPx = (6f * density).toInt()
        if (scale <= 1.3f) for (idx in uniqueKeys.indices) {
            val (pkg, userId) = uniqueKeys[idx]
            val iv = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val lp = LinearLayout.LayoutParams(iconSizePx, iconSizePx)
            if (idx > 0) lp.marginStart = iconGapPx
            iconStrip.addView(iv, lp)
            bindIcon(iv, pkg, userId)
        }
        iconStrip.visibility = if (iconStrip.childCount > 0 && scale <= 1.3f) View.VISIBLE else View.GONE

        val chevron = ensureChevron(content, ctx, density)
        chevron.imageTintList = ColorStateList.valueOf(NotificationStyle.secondaryTextColor(ctx))
        chevron.animate().rotation(0f).setDuration(200).start()
        chevron.visibility = View.VISIBLE

        val toggleExpand =
            View.OnClickListener { v ->
                if (other) otherExpanded = true else expanded = true
                ExtHaptics.click(v)
                (hostView as? NotificationStackScrollLayout)?.onExtSilentCollapseChanged()
            }
        content.setOnClickListener(toggleExpand)
        label.setOnClickListener(toggleExpand)
        header.setFoldAction(false)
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
        other: Boolean,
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
        val minHeight = maxOf(snap.originalHeight, label.lineHeight + (12 * ctx.resources.displayMetrics.density).toInt())
        if (headerLp != null && headerLp.height != minHeight) {
            headerLp.height = minHeight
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

        val titleText = if (other) ctx.getString(R.string.ext_other_count, count)
            else ctx.getString(R.string.ext_silent_notifications_title)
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
        label.maxLines = 1
        label.ellipsize = android.text.TextUtils.TruncateAt.END
        label.setTextColor(textColor)
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, snap.labelTextSizePx)
        label.typeface = snap.labelTypeface

        content.findViewById<View>(R.id.ext_silent_icon_strip)?.visibility = View.GONE
        val chevron = ensureChevron(content, ctx, ctx.resources.displayMetrics.density)
        chevron.imageTintList = ColorStateList.valueOf(accentColor)
        chevron.animate().rotation(-90f).setDuration(200).start()
        chevron.visibility = View.VISIBLE
        if (clearBtn != null) {
            clearBtn.visibility = if (snap.desiredClearVisible) View.VISIBLE else View.GONE
        }

        val collapseListener =
            View.OnClickListener { v ->
                if (other) otherExpanded = false else expanded = false
                ExtHaptics.click(v)
                (hostView as? NotificationStackScrollLayout)?.onExtSilentCollapseChanged()
            }
        content.setOnClickListener(collapseListener)
        label.setOnClickListener(collapseListener)
        header.setFoldAction(true)
        chevron.setOnClickListener(collapseListener)

        snap.mode = MODE_EXPANDED
        snap.lastCount = count
        snap.lastPackageSig = 0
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
        snap.lastPackageSig = 0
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
    ): ImageView {
        val existing = content.findViewById<ImageView>(R.id.ext_silent_chevron)
        if (existing != null) return existing
        return ImageView(ctx)
            .apply {
                id = R.id.ext_silent_chevron
                setImageResource(R.drawable.ic_chevron_icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            .also { view ->
                val lp =
                    LinearLayout.LayoutParams(
                        (20f * density).toInt(),
                        (20f * density).toInt(),
                    )
                val clearBtn = content.findViewById<View>(R.id.btn_clear_all)
                val insertIndex = if (clearBtn != null) content.indexOfChild(clearBtn) else content.childCount
                content.addView(view, insertIndex.coerceAtLeast(0), lp)
            }
    }

    private fun bindIcon(view: ImageView, pkg: String, userId: Int) {
        val ctx = view.context
        val key = "$pkg:$userId"
        iconCache.get(key)?.let {
            view.setImageDrawable(it.newDrawable(ctx.resources))
            return
        }
        // The strip is rebuilt on membership changes. Never attach a result to a recycled slot.
        ShadeActions.worker?.execute {
            val icon = runCatching {
                val user = android.os.UserHandle.of(userId)
                val pm = ctx.createContextAsUser(user, 0).packageManager
                pm.getUserBadgedIcon(pm.getApplicationIcon(pkg), user)
            }.getOrNull()
            ctx.mainExecutor.execute done@{
                icon?.constantState?.let { iconCache.put(key, it) }
                if (view.parent == null) return@done
                if (icon == null) view.visibility = View.GONE else view.setImageDrawable(icon)
            }
        }
    }
}
