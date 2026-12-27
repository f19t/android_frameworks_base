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

package com.android.server.audio;

import android.annotation.NonNull;
import android.app.ActivityManagerInternal;
import android.content.ContentResolver;
import android.database.ContentObserver;
import android.media.AppVolume;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;
import android.util.SparseArray;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.util.ArrayUtils;
import com.android.internal.util.Preconditions;
import com.android.server.LocalServices;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 分应用音量。
 *
 * <p>系统给每个播放器留了一个独立于应用自身音量的倍率（{@code IPlayer.setVolume}），这里按 uid 记录
 * 音量并写入该倍率。同样使用这个倍率的只有 {@link PlaybackActivityMonitor} 的来电静音，两者的协调方式是：
 * 被来电静音的播放器在这里一律跳过，通话结束时由 {@link #getVolume} 给出要恢复的值。
 *
 * <p>与 {@link PlaybackActivityMonitor} 共用一把锁，保证同一个播放器收到的倍率顺序与状态变化一致。
 * 只处理普通应用的播放器，它们都在别的进程，而 {@code IPlayer} 的方法全部是 oneway，所以持锁调用不会
 * 阻塞，也不会重入。
 *
 * <p>音量只保存在内存里，应用重启后仍有效，手机重启后恢复为 100%。
 */
final class AppVolumeController {
    private static final String TAG = "AS.AppVolumeController";

    private static final String KEY_FEATURES_ENABLED = "ext_features_enabled";
    private static final String KEY_APP_VOLUME = "ext_app_volume";

    private static final float DEFAULT_VOLUME = 1.0f;

    private final Object mPlayerLock;
    /** 所有已登记的播放器，以 piid 为键，由 {@link PlaybackActivityMonitor} 维护。 */
    @GuardedBy("mPlayerLock")
    private final Map<Integer, AudioPlaybackConfiguration> mPlayers;
    /** 正被来电静音的播放器 piid，由 {@link PlaybackActivityMonitor} 维护。 */
    @GuardedBy("mPlayerLock")
    private final Collection<Integer> mPlayersMutedForCall;

    @GuardedBy("mPlayerLock")
    private boolean mEnabled = false;
    /** uid 到音量，只保存不是 100% 的应用。uid 自带用户信息，各用户、工作资料互不影响。 */
    @GuardedBy("mPlayerLock")
    private final SparseArray<Float> mVolumes = new SparseArray<>();

    // 以下三个字段在 start() 中赋值，之后不变。
    private ContentResolver mContentResolver;
    private SettingsAdapter mSettings;
    private Handler mHandler;

    AppVolumeController(@NonNull Object playerLock,
            @NonNull Map<Integer, AudioPlaybackConfiguration> players,
            @NonNull Collection<Integer> playersMutedForCall) {
        mPlayerLock = playerLock;
        mPlayers = players;
        mPlayersMutedForCall = playersMutedForCall;
    }

    //=================================================================
    // 开关

    /** 开始监听开关。总开关不为 0 且功能开关为 1 时功能才生效。 */
    void start(@NonNull ContentResolver contentResolver, @NonNull SettingsAdapter settings,
            @NonNull Handler handler) {
        mContentResolver = contentResolver;
        mSettings = settings;
        mHandler = handler;
        // 告诉设置 App 系统里有这个功能，否则它的开关是灰的。
        SystemProperties.set("sys." + KEY_APP_VOLUME, "1");
        final ContentObserver observer = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                updateEnabled(false /*userSwitched*/);
            }
        };
        contentResolver.registerContentObserver(Settings.Secure.getUriFor(KEY_FEATURES_ENABLED),
                false, observer, UserHandle.USER_ALL);
        contentResolver.registerContentObserver(Settings.Secure.getUriFor(KEY_APP_VOLUME),
                false, observer, UserHandle.USER_ALL);
        handler.post(() -> updateEnabled(false /*userSwitched*/));
    }

    void onUserSwitched() {
        mHandler.post(() -> updateEnabled(true /*userSwitched*/));
    }

    private void updateEnabled(boolean userSwitched) {
        final boolean enabled =
                mSettings.getSecureIntForUser(mContentResolver, KEY_FEATURES_ENABLED, 1,
                        UserHandle.USER_CURRENT) != 0
                && mSettings.getSecureIntForUser(mContentResolver, KEY_APP_VOLUME, 0,
                        UserHandle.USER_CURRENT) == 1;
        synchronized (mPlayerLock) {
            if (mEnabled == enabled) {
                return;
            }
            mEnabled = enabled;
            for (AudioPlaybackConfiguration apc : mPlayers.values()) {
                if (mVolumes.contains(apc.getClientUid())) {
                    applyVolume(apc);
                }
            }
            // 用户主动关闭时忘掉所有音量。只是切换到没开此功能的用户时保留，切回来继续用。
            if (!enabled && !userSwitched) {
                mVolumes.clear();
            }
        }
    }

    //=================================================================
    // 供 AudioService 调用，权限由调用处校验

    /** 返回当前用户（含工作资料等）中正在播放声音的应用，功能关闭时为空。 */
    @NonNull
    List<AppVolume> getAppVolumes() {
        final SparseArray<AppVolume> volumes = new SparseArray<>();
        synchronized (mPlayerLock) {
            if (!mEnabled) {
                return new ArrayList<>();
            }
            for (AudioPlaybackConfiguration apc : mPlayers.values()) {
                // 不用 isActive()：音量调到 0 的播放器会被它当作没有在播放。
                if (!isSupported(apc) || apc.getPlayerState()
                        != AudioPlaybackConfiguration.PLAYER_STATE_STARTED) {
                    continue;
                }
                final AppVolume volume = new AppVolume();
                volume.uid = apc.getClientUid();
                volume.volume = getVolume(apc);
                volumes.put(volume.uid, volume);
            }
        }
        // 会用到 ActivityManager 的锁，所以放在 mPlayerLock 之外。
        final int[] userIds =
                LocalServices.getService(ActivityManagerInternal.class).getCurrentProfileIds();
        final ArrayList<AppVolume> result = new ArrayList<>(volumes.size());
        for (int i = 0; i < volumes.size(); i++) {
            if (ArrayUtils.contains(userIds, UserHandle.getUserId(volumes.keyAt(i)))) {
                result.add(volumes.valueAt(i));
            }
        }
        return result;
    }

    /** 设置应用的音量，对它现有和以后的播放器都生效。功能关闭时不做任何事。 */
    void setAppVolume(int uid, float volume) {
        Preconditions.checkArgument(UserHandle.isApp(uid), "not an app uid: " + uid);
        // 只允许衰减，不允许放大；NaN 也在这里被拒绝。
        Preconditions.checkArgumentInRange(volume, 0.0f, 1.0f, "volume");
        synchronized (mPlayerLock) {
            if (!mEnabled) {
                return;
            }
            if (volume == DEFAULT_VOLUME) {
                mVolumes.remove(uid);
            } else {
                mVolumes.put(uid, volume);
            }
            for (AudioPlaybackConfiguration apc : mPlayers.values()) {
                if (apc.getClientUid() == uid) {
                    applyVolume(apc);
                }
            }
        }
    }

    //=================================================================
    // 供 PlaybackActivityMonitor 调用

    /**
     * 播放器登记或上报事件时调用，让新播放器在出声前就用上应用的音量。
     *
     * <p>只在登记时设置不够：OpenSL ES 播放器登记时还没有关联音轨，此时收到的倍率会被存下但不会作用
     * 到音轨。它关联音轨后会马上上报 PLAYER_UPDATE_PORT_ID，那时再设置一次；开始播放时也再设置一次，
     * 作为没有上报端口的播放器的保障。
     */
    @GuardedBy("mPlayerLock")
    void onPlayerEvent(@NonNull AudioPlaybackConfiguration apc, int event) {
        if (!mEnabled || !mVolumes.contains(apc.getClientUid())) {
            return;
        }
        if (event == AudioPlaybackConfiguration.PLAYER_STATE_IDLE
                || event == AudioPlaybackConfiguration.PLAYER_UPDATE_PORT_ID
                || event == AudioPlaybackConfiguration.PLAYER_STATE_STARTED) {
            applyVolume(apc);
        }
    }

    /** 播放器在没有被来电静音时应有的倍率。 */
    @GuardedBy("mPlayerLock")
    float getVolume(@NonNull AudioPlaybackConfiguration apc) {
        return mEnabled ? mVolumes.get(apc.getClientUid(), DEFAULT_VOLUME) : DEFAULT_VOLUME;
    }

    @GuardedBy("mPlayerLock")
    void dump(@NonNull PrintWriter pw) {
        pw.println("\n  app volumes: enabled=" + mEnabled);
        for (int i = 0; i < mVolumes.size(); i++) {
            pw.println("    uid:" + mVolumes.keyAt(i) + " volume:" + mVolumes.valueAt(i));
        }
    }

    //=================================================================

    @GuardedBy("mPlayerLock")
    private void applyVolume(@NonNull AudioPlaybackConfiguration apc) {
        if (!isSupported(apc) || mPlayersMutedForCall.contains(apc.getPlayerInterfaceId())) {
            return;
        }
        try {
            apc.getPlayerProxy().setVolume(getVolume(apc));
        } catch (Exception e) {
            // 播放器所在进程可能刚好退出。
            Slog.w(TAG, "error setting volume of player " + apc.getPlayerInterfaceId(), e);
        }
    }

    /**
     * 只处理普通应用。系统进程自己的播放器是同进程的同步调用，在持锁时调用有死锁风险，也不需要调节。
     *
     * <p>SoundPool 忽略这个倍率（见 {@code SoundPool.playerSetVolume}），设置了也没有效果。
     * AAudio 的 MMAP 共享流同样会忽略它，但系统侧分辨不出这种流，只能照常处理。
     */
    private static boolean isSupported(@NonNull AudioPlaybackConfiguration apc) {
        return UserHandle.isApp(apc.getClientUid()) && apc.getPlayerType()
                != AudioPlaybackConfiguration.PLAYER_TYPE_JAM_SOUNDPOOL;
    }
}
