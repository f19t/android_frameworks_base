package com.android.settingslib.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.TypedValue
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.android.settingslib.widget.theme.R
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 统一渲染设置卡片的组间间距与组内文字左缘内缩细分隔线（参考 iOS / 澎湃OS 风格）。
 * 默认通过 [SettingsPreferenceGroupAdapter] 读取位置状态，也可传入自定义提供器供首页适配器复用。
 */
class ExtSettingsCardDecoration @JvmOverloads constructor(
    context: Context,
    private val positionStateProvider: ((RecyclerView.Adapter<*>, Int) -> Int)? = null,
) : RecyclerView.ItemDecoration() {

    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = context.getColor(R.color.ext_settings_divider_color)
    }
    private val density = context.resources.displayMetrics.density
    private val strokeHeightPx = max(1, (0.5f * density).roundToInt())
    private val cardGapPx = context.resources.getDimensionPixelSize(R.dimen.ext_settings_card_gap)
    private val edgeInsetPx =
        context.resources.getDimensionPixelSize(R.dimen.ext_settings_divider_edge_inset)
    private val cardHorizontalMarginPx = resolveCardHorizontalMargin(context)

    private fun resolveCardHorizontalMargin(context: Context): Int {
        val out = TypedValue()
        return if (context.theme.resolveAttribute(
                android.R.attr.listPreferredItemPaddingStart, out, true
            )
        ) {
            TypedValue.complexToDimensionPixelSize(out.data, context.resources.displayMetrics)
        } else {
            (16f * density).roundToInt()
        }
    }

    private fun resolveState(adapter: RecyclerView.Adapter<*>?, position: Int): Int {
        if (adapter == null || position < 0 || position >= adapter.itemCount) return 0
        positionStateProvider?.let { return it(adapter, position) }
        return if (adapter is SettingsPreferenceGroupAdapter) {
            adapter.getItemPositionState(position)
        } else {
            0
        }
    }

    override fun getItemOffsets(
        outRect: android.graphics.Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State,
    ) {
        val adapter = parent.adapter ?: return
        val position = parent.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) return
        val currentState = resolveState(adapter, position)
        outRect.bottom = when (currentState) {
            android.R.attr.state_first, android.R.attr.state_middle -> 0
            android.R.attr.state_last, android.R.attr.state_single -> {
                val nextState = resolveState(adapter, position + 1)
                if (nextState == android.R.attr.state_first ||
                    nextState == android.R.attr.state_single
                ) {
                    cardGapPx
                } else {
                    0
                }
            }
            else -> 0
        }
    }

    override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val adapter = parent.adapter ?: return
        dividerPaint.color = parent.context.getColor(R.color.ext_settings_divider_color)

        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION) continue
            val posState = resolveState(adapter, position)
            if (posState != android.R.attr.state_first &&
                posState != android.R.attr.state_middle
            ) {
                continue
            }

            val cardLeft = child.left + cardHorizontalMarginPx
            val cardRight = child.right - cardHorizontalMarginPx
            val minLeft = cardLeft + edgeInsetPx
            val maxRight = cardRight - edgeInsetPx
            if (maxRight <= minLeft) continue

            val titleView = child.findViewById<View>(android.R.id.title)
            val isRtl = child.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val left: Int
            val right: Int
            if (titleView != null && titleView.visibility == View.VISIBLE && titleView.width > 0) {
                val titleOffset = offsetLeftInAncestor(titleView, child)
                if (isRtl) {
                    left = minLeft
                    right = (child.left + titleOffset + titleView.width).coerceIn(minLeft, maxRight)
                } else {
                    left = (child.left + titleOffset).coerceIn(minLeft, maxRight)
                    right = maxRight
                }
            } else {
                left = minLeft
                right = maxRight
            }

            val bottom = child.bottom + child.translationY.roundToInt()
            c.drawRect(
                left.toFloat(),
                (bottom - strokeHeightPx).toFloat(),
                right.toFloat(),
                bottom.toFloat(),
                dividerPaint,
            )
        }
    }

    private fun offsetLeftInAncestor(view: View, ancestor: View): Int {
        var offset = 0
        var current: View? = view
        while (current != null && current !== ancestor) {
            offset += current.left
            current = current.parent as? View
        }
        return if (current === ancestor) offset else 0
    }
}
