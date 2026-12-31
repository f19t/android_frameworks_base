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

package android.app;

import android.animation.ValueAnimator;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Outline;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemProperties;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;

import com.android.internal.dynamicanimation.animation.FloatValueHolder;
import com.android.internal.dynamicanimation.animation.SpringAnimation;
import com.android.internal.dynamicanimation.animation.SpringForce;

/**
 * 全局底部弹窗与下拉手势辅助类。
 *
 * <p>仅对标准居中模态弹窗生效：落底（左右留 12dp、底留 28dp、宽屏限宽 440dp、内容区 32dp 圆角），
 * 以展开弹簧滑入，并支持跟手下拉关闭与上拉 15% 阻力。开关关闭时与原生完全一致。
 *
 * @hide
 */
public final class ExtBottomDialogHelper {
    private static final String PROP_REGISTERED = "sys.ext_bottom_dialog";
    private static final String KEY_MASTER = "ext_features_enabled";
    private static final String KEY_ENABLED = "ext_bottom_dialog";

    private static final float ENTER_OFFSET_DP = 220f;
    private static final float BOTTOM_MARGIN_DP = 28f;
    private static final float SIDE_MARGIN_DP = 12f;
    private static final float MAX_WIDTH_DP = 440f;
    private static final float CORNER_RADIUS_DP = 32f;
    private static final float DISMISS_DISTANCE_DP = 110f;
    private static final float DISMISS_VELOCITY_DP = 300f;
    private static final float UPWARD_RESISTANCE = 0.15f;

    private static final float OPEN_STIFFNESS = 204f;
    private static final float OPEN_DAMPING = 0.80f;
    private static final float CLOSE_STIFFNESS = 305f;
    private static final float CLOSE_DAMPING = 0.90f;

    private static volatile boolean sEnabled;
    private static volatile boolean sObserverRegistered;

    private final Dialog mDialog;
    private final Window mWindow;
    private final View mDecor;
    private final float mDensity;
    private final int mTouchSlop;
    private final int[] mTmpLoc = new int[2];

    @Nullable private VelocityTracker mVelocityTracker;
    @Nullable private SpringAnimation mSpringAnim;
    private float mDownRawX;
    private float mDownRawY;
    private float mDragStartRawY;
    private boolean mChildCanScrollUp;
    private boolean mDragging;
    private boolean mReset;

    private ExtBottomDialogHelper(Dialog dialog, Window window, View decor) {
        mDialog = dialog;
        mWindow = window;
        mDecor = decor;
        final Context ctx = dialog.mContext;
        mDensity = ctx.getResources().getDisplayMetrics().density;
        mTouchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
    }

    /** 在系统服务进程启动时登记属性，供设置 App 检测该功能是否已编入系统。 */
    public static void registerSystemProperty() {
        try {
            SystemProperties.set(PROP_REGISTERED, "1");
        } catch (Throwable ignored) {
            // 忽略异常，避免影响系统启动。
        }
    }

    private static void initIfNeeded(@Nullable Context context) {
        if (context == null || sObserverRegistered) {
            return;
        }
        synchronized (ExtBottomDialogHelper.class) {
            if (sObserverRegistered) {
                return;
            }
            sObserverRegistered = true;
            final Context appCtx = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
            updateEnabled(appCtx);
            try {
                final Looper mainLooper = Looper.getMainLooper();
                if (mainLooper != null) {
                    final ContentResolver resolver = appCtx.getContentResolver();
                    final ContentObserver observer = new ContentObserver(new Handler(mainLooper)) {
                        @Override
                        public void onChange(boolean selfChange) {
                            updateEnabled(appCtx);
                        }
                    };
                    resolver.registerContentObserver(
                            Settings.Secure.getUriFor(KEY_MASTER), false, observer);
                    resolver.registerContentObserver(
                            Settings.Secure.getUriFor(KEY_ENABLED), false, observer);
                }
            } catch (Throwable ignored) {
                // isolated 进程或无权限场景下安全回退。
            }
        }
    }

    private static void updateEnabled(Context context) {
        try {
            final ContentResolver resolver = context.getContentResolver();
            final int master = Settings.Secure.getInt(resolver, KEY_MASTER, 1);
            final int feature = Settings.Secure.getInt(resolver, KEY_ENABLED, 0);
            sEnabled = master != 0 && feature == 1;
        } catch (Throwable ignored) {
            sEnabled = false;
        }
    }

    private static boolean isEnabled(@Nullable Context context) {
        initIfNeeded(context);
        return sEnabled;
    }

    @Nullable
    static ExtBottomDialogHelper prepareShow(
            @Nullable Dialog dialog,
            @Nullable Window window,
            @Nullable View decor,
            @Nullable WindowManager.LayoutParams lp) {
        if (dialog == null || window == null || decor == null || lp == null) {
            return null;
        }
        final Context context = dialog.mContext;
        if (!isEnabled(context)) {
            return null;
        }
        if (!shouldTransform(dialog, window, lp)) {
            return null;
        }

        final DisplayMetrics dm = context.getResources().getDisplayMetrics();
        final float density = dm.density;
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.y = dpToPx(density, BOTTOM_MARGIN_DP);

        if (isAlertDialog(dialog)
                && (lp.width == ViewGroup.LayoutParams.MATCH_PARENT
                        || lp.width == ViewGroup.LayoutParams.WRAP_CONTENT)) {
            final int maxAllowed = dm.widthPixels - dpToPx(density, SIDE_MARGIN_DP * 2f);
            lp.width = Math.min(maxAllowed, dpToPx(density, MAX_WIDTH_DP));
        }
        if (isAlertDialog(dialog)) {
            ExtDialogButtons.styleBeforeFirstDraw(context, decor, lp.width);
        }

        final View content = decor.findViewById(com.android.internal.R.id.content);
        if (content != null) {
            final float radiusPx = dpToPx(density, CORNER_RADIUS_DP);
            content.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
                }
            });
            content.setClipToOutline(true);
        }

        return new ExtBottomDialogHelper(dialog, window, decor);
    }

    private static boolean shouldTransform(
            Dialog dialog, Window window, WindowManager.LayoutParams lp) {
        if (!window.isFloating()) {
            return false;
        }
        if ((lp.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) == 0) {
            return false;
        }
        if (lp.width == ViewGroup.LayoutParams.MATCH_PARENT
                && lp.height == ViewGroup.LayoutParams.MATCH_PARENT) {
            return false;
        }
        if (lp.type == WindowManager.LayoutParams.TYPE_TOAST
                || lp.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD
                || lp.type == WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY) {
            return false;
        }
        final int verticalGravity = lp.gravity & Gravity.VERTICAL_GRAVITY_MASK;
        if (verticalGravity != 0 && verticalGravity != Gravity.CENTER_VERTICAL) {
            return false;
        }
        if (lp.x != 0 || lp.y != 0) {
            return false;
        }
        Class<?> cls = dialog.getClass();
        while (cls != null && cls != Dialog.class && cls != Object.class) {
            final String name = cls.getName();
            if (name.contains("BottomSheet")
                    || name.contains("Popup")
                    || name.contains("ProgressDialog")) {
                return false;
            }
            cls = cls.getSuperclass();
        }
        return true;
    }

    private static boolean isAlertDialog(Dialog dialog) {
        if (dialog instanceof AlertDialog) {
            return true;
        }
        Class<?> cls = dialog.getClass();
        while (cls != null && cls != Dialog.class && cls != Object.class) {
            if (cls.getName().contains("AlertDialog")) {
                return true;
            }
            cls = cls.getSuperclass();
        }
        return false;
    }

    void playEnterAnimation() {
        if (mReset || !ValueAnimator.areAnimatorsEnabled()) {
            return;
        }
        mDecor.setTranslationY(dpToPx(mDensity, ENTER_OFFSET_DP));
        mDecor.setAlpha(0f);

        final ViewTreeObserver observer = mDecor.getViewTreeObserver();
        if (observer == null || !observer.isAlive()) {
            startEnterSpring();
            return;
        }
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                final ViewTreeObserver vto = mDecor.getViewTreeObserver();
                if (vto != null && vto.isAlive()) {
                    vto.removeOnPreDrawListener(this);
                }
                if (!mReset) {
                    startEnterSpring();
                }
                return true;
            }
        });
    }

    private SpringAnimation createTranslationYSpring(
            float targetY, float stiffness, float damping, float startVelocityPx) {
        final FloatValueHolder holder = new FloatValueHolder(mDecor.getTranslationY());
        final SpringAnimation spring = new SpringAnimation(holder, targetY);
        spring.setSpring(new SpringForce(targetY)
                .setStiffness(stiffness)
                .setDampingRatio(damping));
        spring.setStartVelocity(startVelocityPx);
        spring.addUpdateListener((animation, value, velocity) -> {
            if (!mReset) {
                mDecor.setTranslationY(value);
            }
        });
        return spring;
    }

    private void startEnterSpring() {
        cancelSpring();
        final SpringAnimation spring =
                createTranslationYSpring(0f, OPEN_STIFFNESS, OPEN_DAMPING, 0f);
        mSpringAnim = spring;
        spring.start();
        mDecor.animate().alpha(1f).setDuration(180L).start();
    }

    boolean onDispatchTouchEvent(@NonNull MotionEvent ev) {
        if (mReset) {
            return false;
        }
        final int action = ev.getActionMasked();
        final float rawX = ev.getRawX();
        final float rawY = ev.getRawY();

        if (action == MotionEvent.ACTION_DOWN) {
            recycleVelocityTracker();
            mVelocityTracker = VelocityTracker.obtain();
            addRawMovement(ev);
            mDownRawX = rawX;
            mDownRawY = rawY;
            mDragging = false;
            mChildCanScrollUp = canScrollableChildScroll(mDecor, rawX, rawY, -1);
            return false;
        }

        if (mVelocityTracker != null) {
            addRawMovement(ev);
        }

        if (action == MotionEvent.ACTION_MOVE) {
            if (!mDragging) {
                final float dx = rawX - mDownRawX;
                final float dy = rawY - mDownRawY;
                if (Math.abs(dy) > mTouchSlop && Math.abs(dy) > Math.abs(dx)) {
                    final boolean allowDown = dy > 0f && !mChildCanScrollUp && mDialog.mCancelable;
                    final boolean allowUp =
                            dy < 0f && !canScrollableChildScroll(mDecor, mDownRawX, mDownRawY, 1);
                    if (allowDown || allowUp) {
                        mDragging = true;
                        mDragStartRawY = rawY;
                        cancelSpring();
                        mDecor.animate().cancel();
                        mDecor.setAlpha(1f);
                        final MotionEvent cancelEvent = MotionEvent.obtain(ev);
                        cancelEvent.setAction(MotionEvent.ACTION_CANCEL);
                        mWindow.superDispatchTouchEvent(cancelEvent);
                        cancelEvent.recycle();
                    }
                }
            }
            if (mDragging) {
                final float dragDy = rawY - mDragStartRawY;
                mDecor.setTranslationY(dragDy >= 0f ? dragDy : dragDy * UPWARD_RESISTANCE);
                return true;
            }
            return false;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (!mDragging) {
                recycleVelocityTracker();
                return false;
            }
            float vyPx = 0f;
            if (mVelocityTracker != null) {
                mVelocityTracker.computeCurrentVelocity(1000);
                vyPx = mVelocityTracker.getYVelocity();
            }
            recycleVelocityTracker();
            mDragging = false;

            final float vyDp = vyPx / mDensity;
            final boolean shouldDismiss = action == MotionEvent.ACTION_UP
                    && mDialog.mCancelable
                    && (vyDp > DISMISS_VELOCITY_DP
                            || mDecor.getTranslationY() > dpToPx(mDensity, DISMISS_DISTANCE_DP));
            if (shouldDismiss) {
                performDismissHaptic();
                animateToDismiss(vyPx);
            } else {
                animateSpringBack(vyPx);
            }
            return true;
        }

        return false;
    }

    private void addRawMovement(MotionEvent ev) {
        if (mVelocityTracker == null) {
            return;
        }
        final MotionEvent rawEvent = MotionEvent.obtain(ev);
        rawEvent.setLocation(ev.getRawX(), ev.getRawY());
        mVelocityTracker.addMovement(rawEvent);
        rawEvent.recycle();
    }

    private void performDismissHaptic() {
        try {
            mDecor.performHapticFeedback(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE);
        } catch (Throwable ignored) {
            // 忽略不支持该触感常量的设备异常。
        }
    }

    private void animateToDismiss(float startVelocityPx) {
        cancelSpring();
        final float targetY = Math.max(mDecor.getHeight(), dpToPx(mDensity, 280f));
        if (!ValueAnimator.areAnimatorsEnabled()) {
            if (!mReset && mDialog.isShowing()) {
                mDialog.cancel();
            }
            return;
        }
        final SpringAnimation spring = createTranslationYSpring(
                targetY, CLOSE_STIFFNESS, CLOSE_DAMPING, Math.max(startVelocityPx, 0f));
        spring.addEndListener((animation, canceled, value, velocity) -> {
            if (!canceled && !mReset && mDialog.isShowing()) {
                mDialog.cancel();
            }
        });
        mSpringAnim = spring;
        spring.start();
    }

    private void animateSpringBack(float startVelocityPx) {
        cancelSpring();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            mDecor.setTranslationY(0f);
            return;
        }
        final SpringAnimation spring = createTranslationYSpring(
                0f, CLOSE_STIFFNESS, CLOSE_DAMPING, startVelocityPx);
        mSpringAnim = spring;
        spring.start();
    }

    private boolean canScrollableChildScroll(View root, float rawX, float rawY, int direction) {
        if (root.getVisibility() != View.VISIBLE) {
            return false;
        }
        root.getLocationOnScreen(mTmpLoc);
        final int left = mTmpLoc[0];
        final int top = mTmpLoc[1];
        if (rawX < left || rawX > left + root.getWidth()
                || rawY < top || rawY > top + root.getHeight()) {
            return false;
        }
        if (root.canScrollVertically(direction)) {
            return true;
        }
        if (root instanceof ViewGroup) {
            final ViewGroup group = (ViewGroup) root;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                if (canScrollableChildScroll(group.getChildAt(i), rawX, rawY, direction)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void cancelSpring() {
        if (mSpringAnim != null) {
            mSpringAnim.cancel();
            mSpringAnim = null;
        }
    }

    private void recycleVelocityTracker() {
        if (mVelocityTracker != null) {
            mVelocityTracker.recycle();
            mVelocityTracker = null;
        }
    }

    void reset() {
        mReset = true;
        cancelSpring();
        mDecor.animate().cancel();
        recycleVelocityTracker();
    }

    private static int dpToPx(float density, float dp) {
        return Math.round(dp * density);
    }
}
