/*
 * Copyright (C) 2026 The LineageOS Project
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

package android.app;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Space;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 底部弹窗的文字和按钮：标题和正文居中；把右下角的小字按钮换成一到两个等宽的大按钮，危险操作用红色。
 *
 * <p>数值来自主仓库 docs/视觉规范.md 的“按钮”和“弹窗”两节。只处理系统应用的标准弹窗，第三方应用的
 * 按钮常有自己的配色，不去改动。
 *
 * @hide
 */
final class ExtDialogButtons {
    private static final int[] STATE_DISABLED = {-android.R.attr.state_enabled};
    private static final int[] STATE_PRESSED = {android.R.attr.state_pressed};
    private static final int[] STATE_DEFAULT = {};

    private static final float HEIGHT_DP = 48f;
    private static final float GAP_DP = 12f;
    private static final float SIDE_DP = 20f;
    private static final float TEXT_PADDING_DP = 12f;
    private static final float TITLE_SP = 19f;
    private static final int TITLE_WEIGHT = 600;
    private static final float MESSAGE_SP = 15f;
    private static final float MESSAGE_LINE_SP = 23f;
    /** 正文超过这个行数时保持左对齐，长段文字居中不好读。 */
    private static final int MAX_CENTERED_LINES = 4;

    /** 以这些词开头的确认按钮视为无法恢复的操作。 */
    private static final String[] DANGER_WORDS = {
        "删除", "卸载", "清除", "清空", "移除", "重置", "抹掉", "强行停止",
        "Delete", "Uninstall", "Clear", "Erase", "Reset", "Force stop",
    };

    private ExtDialogButtons() {}

    /** 自己画的底色，也用来判断按钮是否已经处理过。 */
    private static final class Pill extends GradientDrawable {}

    /** 等第一次绘制前再改，这时应用在 show() 之后设置的文字和颜色都已经生效。 */
    static void styleBeforeFirstDraw(Context context, View decor, int dialogWidth) {
        if ((context.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
            return;
        }
        decor.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                final ViewTreeObserver observer = decor.getViewTreeObserver();
                if (observer.isAlive()) {
                    observer.removeOnPreDrawListener(this);
                }
                // 改过之后跳过这一帧，按新的大小重新布局再画
                final boolean textChanged = styleText(context, decor);
                return !(style(context, decor, dialogWidth) || textChanged);
            }
        });
    }

    /** 标题居中 19 sp、正文居中 15 sp。标题旁边有图标时只改字号，不居中。 */
    private static boolean styleText(Context context, View decor) {
        boolean changed = false;
        final View title =
                findByName(context, decor, com.android.internal.R.id.alertTitle, "alertTitle");
        if (title instanceof TextView && title.getVisibility() == View.VISIBLE) {
            final TextView view = (TextView) title;
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, TITLE_SP);
            view.setTypeface(Typeface.create(view.getTypeface(), TITLE_WEIGHT, false));
            final View icon = findByName(context, decor, com.android.internal.R.id.icon, "icon");
            if (icon == null || icon.getVisibility() != View.VISIBLE) {
                view.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            }
            changed = true;
        }
        final View message = decor.findViewById(android.R.id.message);
        if (message instanceof TextView && message.getVisibility() == View.VISIBLE) {
            final TextView view = (TextView) message;
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, MESSAGE_SP);
            view.setLineHeight(TypedValue.COMPLEX_UNIT_SP, MESSAGE_LINE_SP);
            if (view.getLineCount() <= MAX_CENTERED_LINES) {
                view.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            }
            changed = true;
        }
        return changed;
    }

    /** AndroidX 的弹窗把布局编进应用，编号是应用自己的，要按名字找。 */
    private static View findByName(Context context, View decor, int systemId, String name) {
        final View view = decor.findViewById(systemId);
        if (view != null) {
            return view;
        }
        final int id = context.getResources().getIdentifier(name, "id", context.getPackageName());
        return id != 0 ? decor.findViewById(id) : null;
    }

    private static boolean style(Context context, View decor, int dialogWidth) {
        final View positive = decor.findViewById(android.R.id.button1);
        final View any = positive != null ? positive : decor.findViewById(android.R.id.button2);
        if (any == null || !(any.getParent() instanceof LinearLayout)) {
            return false;
        }
        final LinearLayout bar = (LinearLayout) any.getParent();
        // 系统和 AndroidX 的标准弹窗都用这个名字的容器，其他布局不动
        if (!bar.getClass().getSimpleName().equals("ButtonBarLayout")) {
            return false;
        }
        final List<Button> buttons = new ArrayList<>();
        for (int i = 0; i < bar.getChildCount(); i++) {
            final View child = bar.getChildAt(i);
            if (child instanceof Button && child.getVisibility() == View.VISIBLE) {
                buttons.add((Button) child);
            }
        }
        // 三个按钮放不下，保持原样
        if (buttons.isEmpty() || buttons.size() > 2
                || buttons.get(0).getBackground() instanceof Pill) {
            return false;
        }
        final float density = context.getResources().getDisplayMetrics().density;
        final int gap = Math.round(GAP_DP * density);
        final int side = Math.round(SIDE_DP * density);
        final int textPadding = Math.round(TEXT_PADDING_DP * density);
        final int width = dialogWidth > 0 ? dialogWidth : decor.getWidth();
        final int buttonWidth =
                (width - side * 2 - gap * (buttons.size() - 1)) / buttons.size();
        for (Button button : buttons) {
            final CharSequence text = button.getText();
            if (button.getPaint().measureText(text, 0, text.length())
                    > buttonWidth - textPadding * 2) {
                return false;
            }
        }

        for (int i = 0; i < bar.getChildCount(); i++) {
            final View child = bar.getChildAt(i);
            if (child instanceof Space || child.getClass().getSimpleName().equals("Space")) {
                child.setVisibility(View.GONE);
            }
        }
        bar.setPaddingRelative(side, gap, side, side);
        final boolean night = isNight(context);
        for (int i = 0; i < buttons.size(); i++) {
            final Button button = buttons.get(i);
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, Math.round(HEIGHT_DP * density), 1f);
            lp.setMarginStart(i == 0 ? 0 : gap);
            button.setLayoutParams(lp);
            button.setPaddingRelative(textPadding, 0, textPadding, 0);
            applyStyle(button, button == positive, night, density);
        }
        bar.requestLayout();
        return true;
    }

    private static void applyStyle(Button button, boolean primary, boolean night, float density) {
        final int fill;
        final int pressed;
        final int text;
        if (primary && isDanger(button)) {
            fill = night ? 0xFFD23A31 : 0xFFD02B22;
            pressed = night ? 0xFFA92C25 : 0xFFA8211A;
            text = Color.WHITE;
        } else if (primary) {
            fill = night ? 0xFF2C6FE8 : 0xFF1761E0;
            pressed = night ? 0xFF2259BD : 0xFF124DB4;
            text = Color.WHITE;
        } else {
            fill = night ? 0xFF34383F : 0xFFE9EBF0;
            pressed = night ? 0xFF434851 : 0xFFD9DCE4;
            text = night ? 0xFFF1F2F5 : 0xFF15171B;
        }
        final int disabledFill = night ? 0xFF34383F : 0xFFE9EBF0;
        final int disabledText = night ? 0x80A2A8B3 : 0x80626872;
        final Pill pill = new Pill();
        pill.setCornerRadius(HEIGHT_DP * density / 2f);
        pill.setColor(new ColorStateList(
                new int[][] {STATE_DISABLED, STATE_PRESSED, STATE_DEFAULT},
                new int[] {disabledFill, pressed, fill}));
        button.setBackground(pill);
        button.setBackgroundTintList(null);
        button.setTextColor(new ColorStateList(
                new int[][] {STATE_DISABLED, STATE_DEFAULT},
                new int[] {disabledText, text}));
        button.setStateListAnimator(null);
        button.setElevation(0f);
        button.setMinimumHeight(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinWidth(0);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
    }

    private static boolean isRed(int color) {
        return Color.alpha(color) > 200 && Color.red(color) > 160
                && Color.green(color) < 90 && Color.blue(color) < 90;
    }

    /** 应用已经把按钮设成红色，或者按钮文字是删除一类的词。 */
    private static boolean isDanger(Button button) {
        if (isRed(button.getCurrentTextColor())) {
            return true;
        }
        if (button.getBackground() instanceof GradientDrawable) {
            final ColorStateList fill = ((GradientDrawable) button.getBackground()).getColor();
            if (fill != null && isRed(fill.getDefaultColor())) {
                return true;
            }
        }
        final String text = button.getText().toString().trim();
        for (String word : DANGER_WORDS) {
            if (text.regionMatches(/* ignoreCase= */ true, 0, word, 0, word.length())) {
                return true;
            }
        }
        return false;
    }

    /** 以弹窗自己的主题为准，有的弹窗在深色模式下仍是浅色。 */
    private static boolean isNight(Context context) {
        final TypedValue value = new TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.isLightTheme, value, true)
                && value.type == TypedValue.TYPE_INT_BOOLEAN) {
            return value.data == 0;
        }
        final int mode = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }
}
