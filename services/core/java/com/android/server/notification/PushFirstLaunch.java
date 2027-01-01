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

package com.android.server.notification;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityOptions;
import android.content.Intent;
import android.util.Slog;
import android.util.SparseIntArray;

import com.android.server.LocalServices;
import com.android.server.wm.ActivityInterceptorCallback;
import com.android.server.wm.ActivityTaskManagerInternal;

/**
 * 新装的应用首次打开时，先打开设置应用里的界面询问接收方式，选完再继续打开。
 *
 * <p>机型伪装随进程启动下发，所以必须在应用进程启动之前选好。使用系统预留给产品的启动拦截位，
 * 不改启动流程的代码。回调时持有 WindowManager 的全局锁，只读快照，不做耗时操作。
 */
final class PushFirstLaunch implements ActivityInterceptorCallback {
    private static final String TAG = "ExtPush";

    /** 与 ExtSettings 的 PushChooserActivity 对应。 */
    private static final String CHOOSER_CLASS = "org.f19t.settings.push.PushChooserActivity";
    private static final String EXTRA_COMPONENT = "component";
    private static final String EXTRA_USER_ID = "user_id";

    /** 询问界面没有正常给出结果时，最多拦这么多次，避免应用一直打不开。 */
    private static final int MAX_ASK_COUNT = 3;

    /** 开机以来各应用被拦截的次数，只在持有全局锁时访问。 */
    private final SparseIntArray mAskCounts = new SparseIntArray();

    private PushFirstLaunch() {}

    static void register() {
        final ActivityTaskManagerInternal atm =
                LocalServices.getService(ActivityTaskManagerInternal.class);
        try {
            atm.registerActivityStartInterceptor(PRODUCT_ORDERED_ID, new PushFirstLaunch());
        } catch (IllegalArgumentException e) {
            // 拦截位被占用时只是不询问，按默认方式处理
            Slog.w(TAG, "Failed to register launch interceptor", e);
        }
    }

    @Override
    @Nullable
    public ActivityInterceptResult onInterceptActivityLaunch(
            @NonNull ActivityInterceptorInfo info) {
        final int uid = info.getActivityInfo().applicationInfo.uid;
        if (!PushController.shouldAsk(uid, info.getRealCallingUid())) {
            return null;
        }
        final Intent intent = info.getIntent();
        if (!Intent.ACTION_MAIN.equals(intent.getAction())
                || !intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            return null;
        }
        final int count = mAskCounts.get(uid, 0);
        if (count >= MAX_ASK_COUNT) {
            return null;
        }
        mAskCounts.put(uid, count + 1);
        final Intent chooser = new Intent()
                .setClassName(PushController.SETTINGS_PACKAGE, CHOOSER_CLASS)
                .putExtra(EXTRA_COMPONENT, info.getActivityInfo().getComponentName())
                .putExtra(EXTRA_USER_ID, info.getUserId())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        return new ActivityInterceptResult(chooser, ActivityOptions.makeBasic());
    }
}
