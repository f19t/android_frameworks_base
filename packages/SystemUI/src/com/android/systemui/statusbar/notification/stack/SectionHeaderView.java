/*
 * Copyright (C) 2019 The Android Open Source Project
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

package com.android.systemui.statusbar.notification.stack;

import static androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK;

import android.annotation.ColorInt;
import android.annotation.Nullable;
import android.annotation.StringRes;
import android.content.Context;
import android.content.res.ColorStateList;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.view.ViewCompat;

import com.android.systemui.ext.notification.NotificationStyle;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.notification.row.StackScrollerDecorView;

/**
 * Header displayed above a notification section in the shade. Currently used for Alerting and
 * Silent sections.
 */
public class SectionHeaderView extends StackScrollerDecorView {

    private ViewGroup mContents;
    private TextView mLabelView;
    private ImageView mClearAllButton;
    @StringRes @Nullable private Integer mLabelTextId;
    @Nullable private View.OnClickListener mLabelClickListener = null;
    @Nullable private View.OnClickListener mOnClearClickListener = null;

    public SectionHeaderView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onFinishInflate() {
        mContents = requireViewById(R.id.content);
        bindContents();
        super.onFinishInflate();
        setVisible(true /* visible */, false /* animate */);
    }

    private void bindContents() {
        mLabelView = requireViewById(R.id.header_label);
        mClearAllButton = requireViewById(R.id.btn_clear_all);
        if (mOnClearClickListener != null) {
            mClearAllButton.setOnClickListener(mOnClearClickListener);
        }
        if (mLabelClickListener != null) {
            mLabelView.setOnClickListener(mLabelClickListener);
        }
        if (mLabelTextId != null) {
            mLabelView.setText(mLabelTextId);
        }
        mLabelView.setAccessibilityHeading(true);
        ViewCompat.replaceAccessibilityAction(
                mLabelView,
                ACTION_CLICK,
                getResources().getString(
                        R.string.accessibility_notification_section_header_open_settings),
                null
        );
    }

    @Override
    protected View findContentView() {
        return mContents;
    }

    @Override
    protected View findSecondaryView() {
        return null;
    }

    @Override
    public boolean isTransparent() {
        return true;
    }

    /**
     * Show the clear section [X] button
     * @param enabled
     */
    public void setClearSectionButtonEnabled(boolean enabled) {
        if (com.android.systemui.ext.notification.SilentSectionCollapse.deferClearButton(this, enabled)) {
            mClearAllButton.setVisibility(View.GONE);
            return;
        }
        mClearAllButton.setVisibility(enabled ? View.VISIBLE : View.GONE);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        return super.onInterceptTouchEvent(ev);
    }

    /**
     * Fired whenever the user clicks on the body of the header (e.g. no sub-buttons or anything).
     */
    public void setOnHeaderClickListener(View.OnClickListener listener) {
        mLabelClickListener = listener;
        mLabelView.setOnClickListener(listener);
    }

    public void setFoldAction(boolean expanded) {
        ViewCompat.replaceAccessibilityAction(mLabelView, ACTION_CLICK,
                getResources().getString(expanded ? R.string.ext_silent_notifications_collapse
                        : R.string.ext_section_expand), (view, args) -> view.performClick());
    }

    /** 恢复分组头原始的点击跳转设置监听器。 */
    public void restoreOriginalHeaderClickListener() {
        if (mLabelView != null) {
            mLabelView.setOnClickListener(mLabelClickListener);
            ViewCompat.replaceAccessibilityAction(mLabelView, ACTION_CLICK,
                    getResources().getString(
                            R.string.accessibility_notification_section_header_open_settings), null);
        }
    }

    @Override
    protected void applyContentTransformation(float contentAlpha, float translationY) {
        super.applyContentTransformation(contentAlpha, translationY);
        mLabelView.setAlpha(contentAlpha);
        mLabelView.setTranslationY(translationY);
        mClearAllButton.setAlpha(contentAlpha);
        mClearAllButton.setTranslationY(translationY);
    }

    /** Fired when the user clicks on the "X" button on the far right of the header. */
    public void setOnClearAllClickListener(View.OnClickListener listener) {
        mOnClearClickListener = listener;
        mClearAllButton.setOnClickListener(listener);
    }

    @Override
    public boolean needsClippingToShelf() {
        return true;
    }

    /** Sets text to be displayed in the header */
    public void setHeaderText(@StringRes int resId) {
        mLabelTextId = resId;
        mLabelView.setText(resId);
    }

    /** 会话和提醒仅作阅读分隔，不占用静音区的清除按钮或跳转手势。 */
    public void setLightSectionTitle(@StringRes int label) {
        setHeaderText(label);
        mLabelView.setOnClickListener(null);
        mLabelView.setClickable(false);
        mLabelView.setFocusable(false);
        ViewCompat.removeAccessibilityAction(mLabelView, ACTION_CLICK.getId());
        mLabelView.setAllCaps(false);
        mLabelView.setTextSize(13f);
        mLabelView.setTypeface(android.graphics.Typeface.create(
                android.graphics.Typeface.DEFAULT, 500, false));
        mLabelView.setTextColor(NotificationStyle.textColor(getContext()));
        float dp = getResources().getDisplayMetrics().density;
        int edge = Math.round(8 * dp);
        setPaddingRelative(edge, 0, edge, 0);
        ViewGroup.LayoutParams lp = getLayoutParams();
        lp.height = Math.max(Math.round(24 * dp), mLabelView.getLineHeight() + Math.round(5 * dp));
        setLayoutParams(lp);
    }

    void setForegroundColors(@ColorInt int onSurface, @ColorInt int onSurfaceVariant) {
        if (NotificationStyle.getEnabled()) {
            int color = NotificationStyle.textColor(getContext());
            mLabelView.setTextColor(color);
            mClearAllButton.setImageTintList(ColorStateList.valueOf(color));
            return;
        }
        mLabelView.setTextColor(onSurface);
        mClearAllButton.setImageTintList(ColorStateList.valueOf(onSurfaceVariant));
    }
}
