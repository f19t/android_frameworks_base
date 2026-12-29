/*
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

package com.android.server.policy;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;

import java.util.function.BooleanSupplier;

/**
 * 三指手势的开关和生命周期：下滑普通截图，上滑触发万能上岛（内存截屏不入相册）。
 * 手势识别在 {@link ThreeFingersSwipeListener}。
 *
 * 任一开关打开并且设备处于唤醒状态时，才存在监听线程和输入监视器；全部关闭、息屏或 AOD 时都会释放。
 * 创建和释放只在 {@link #mHandler} 上进行，不持有 PhoneWindowManager 的锁：创建输入监视器要拿
 * WindowManagerGlobalLock，持锁调用会造成死锁。
 */
class ThreeFingerScreenshot {

    /** 功能总开关，默认开。 */
    private static final String KEY_FEATURES_ENABLED = "ext_features_enabled";
    /** 三指下滑截图，默认关。 */
    private static final String KEY_THREE_FINGER_SCREENSHOT = "ext_three_finger_screenshot";
    /** 万能上岛（三指上滑），默认关。 */
    private static final String KEY_AI_ISLAND = "ext_ai_island";

    private final Context mContext;
    private final Handler mHandler;
    private final BooleanSupplier mIsAwake;
    private final Runnable mTakeScreenshot;
    private final Runnable mCaptureToIsland;

    /** 在 mHandler 上写入，其他线程可读。 */
    private volatile boolean mDownEnabled;
    private volatile boolean mUpEnabled;
    /** 不监听时为 null。只在 mHandler 上访问。 */
    private ThreeFingersSwipeListener mListener;

    /**
     * @param handler        PhoneWindowManager 的 Handler
     * @param isAwake        默认屏幕是否处于唤醒状态，须可在任意线程读取
     * @param takeScreenshot 下滑截图动作，在 handler 上执行
     */
    ThreeFingerScreenshot(Context context, Handler handler, BooleanSupplier isAwake,
            Runnable takeScreenshot) {
        this(context, handler, isAwake, takeScreenshot, null);
    }

    /**
     * @param captureToIsland 上滑截屏上岛动作（可为 null），在 handler 上执行
     */
    ThreeFingerScreenshot(Context context, Handler handler, BooleanSupplier isAwake,
            Runnable takeScreenshot, Runnable captureToIsland) {
        mContext = context;
        mHandler = handler;
        mIsAwake = isAwake;
        mTakeScreenshot = takeScreenshot;
        mCaptureToIsland = captureToIsland;
    }

    /** 开始监听开关并按当前值生效，只调用一次。 */
    void start() {
        // 告诉设置 App 系统里有这个功能，否则它的开关是灰的。
        SystemProperties.set("sys." + KEY_THREE_FINGER_SCREENSHOT, "1");
        final ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                updateEnabled();
            }
        };
        final ContentResolver resolver = mContext.getContentResolver();
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_FEATURES_ENABLED),
                false, observer, UserHandle.USER_ALL);
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_THREE_FINGER_SCREENSHOT),
                false, observer, UserHandle.USER_ALL);
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_AI_ISLAND),
                false, observer, UserHandle.USER_ALL);
        mHandler.post(this::updateEnabled);
    }

    /** 当前用户已切换。 */
    void onUserSwitched() {
        mHandler.post(this::updateEnabled);
    }

    /** 设备已唤醒或已休眠，须在 isAwake 的值更新之后调用。 */
    void onAwakeChanged() {
        if (mDownEnabled || mUpEnabled) {
            mHandler.post(this::updateListener);
        }
    }

    private void updateEnabled() {
        final ContentResolver resolver = mContext.getContentResolver();
        final boolean master = Settings.Secure.getIntForUser(resolver, KEY_FEATURES_ENABLED, 1,
                UserHandle.USER_CURRENT) != 0;
        mDownEnabled = master && Settings.Secure.getIntForUser(resolver,
                KEY_THREE_FINGER_SCREENSHOT, 0, UserHandle.USER_CURRENT) == 1;
        mUpEnabled = master && mCaptureToIsland != null
                && Settings.Secure.getIntForUser(resolver, KEY_AI_ISLAND, 0,
                        UserHandle.USER_CURRENT) == 1;
        updateListener();
    }

    private void updateListener() {
        final boolean shouldListen = (mDownEnabled || mUpEnabled) && mIsAwake.getAsBoolean();
        if (shouldListen == (mListener != null)) {
            return;
        }
        if (shouldListen) {
            mListener = new ThreeFingersSwipeListener(mContext,
                    new ThreeFingersSwipeListener.Callbacks() {
                        @Override
                        public void onSwipeThreeFingers() {
                            mHandler.post(ThreeFingerScreenshot.this::onSwipeDown);
                        }

                        @Override
                        public void onSwipeUpThreeFingers() {
                            mHandler.post(ThreeFingerScreenshot.this::onSwipeUp);
                        }
                    });
            mListener.start();
        } else {
            mListener.stop();
            mListener = null;
        }
    }

    private void onSwipeDown() {
        // 手势识别后到这里执行前，功能可能已经关闭或设备已经休眠。
        if (mListener != null && mDownEnabled && mIsAwake.getAsBoolean()) {
            mTakeScreenshot.run();
        }
    }

    private void onSwipeUp() {
        if (mListener != null && mUpEnabled && mIsAwake.getAsBoolean()
                && mCaptureToIsland != null) {
            mCaptureToIsland.run();
        }
    }
}
