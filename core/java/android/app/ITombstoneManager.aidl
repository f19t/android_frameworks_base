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

import android.app.TombstoneApp;

/**
 * 墓碑策略与链式启动拦截管理接口（仅平台签名调用）。
 * @hide
 */
interface ITombstoneManager {
    /** 墓碑策略总开关（受 ext_features_enabled 与 ext_tombstone 双重控制）。 */
    boolean isActive();
    void setActive(boolean active);

    /** 是否拦截用户安装的应用在后台唤醒“退出即冻结”的应用。 */
    boolean isChainBlockEnabled();
    void setChainBlockEnabled(boolean enabled);

    /** “退出即冻结”的应用在退出后多少秒冻结。0 = 立刻，其余为 10–300。 */
    int getStrictDelaySeconds();
    void setStrictDelaySeconds(int seconds);

    /** 返回所有默认“退出即冻结”的应用，以及改过档位、内存保留或有拦截计数的应用。 */
    List<TombstoneApp> getApps();

    /** 设置应用档位。TIER_AUTO 清除用户的选择，恢复默认档位。 */
    void setAppTier(String packageName, int userId, int tier);

    /** 清空链式启动拦截计数。 */
    void clearBlockedCounts();

    /**
     * 更新应用在小窗中的形态（仅平台签名/SystemUI 调用）。
     * state: 0 = NONE（无）, 1 = VISIBLE（普通小窗/迷你态豁免冻结）, 2 = EDGE_DOCKED（贴边延迟 180 秒冻结）。
     */
    void setFreeformTaskState(String packageName, int userId, int state);

    /** 独立于冻结档位。返回 false 表示优先保留名额已满。 */
    boolean setMemoryPolicy(String packageName, int userId, int policy);
}
