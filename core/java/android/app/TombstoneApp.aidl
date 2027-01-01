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

/**
 * 单个应用的墓碑策略档位与链式启动拦截计数。
 * @hide
 */
parcelable TombstoneApp {
    /** 永不冻结。 */
    const int TIER_UNRESTRICTED = 0;
    /** 跟随系统原生冻结行为。 */
    const int TIER_DEFAULT = 1;
    /** 退出即冻结：离开应用后立刻冻结，并限制其他后台应用唤醒。用户安装的应用默认为这一档。 */
    const int TIER_STRICT = 2;
    /** 只用于设置：清除用户的选择，恢复该应用的默认档位。 */
    const int TIER_AUTO = -1;

    String packageName;
    int userId;
    /** 实际生效的档位，不会是 TIER_AUTO。 */
    int tier;
    /** 与该应用的默认档位不同，包括自动降级。 */
    boolean custom;
    int blockedCount;

    const int MEMORY_DEFAULT = 0;
    const int MEMORY_KEEP = 1;
    const int MEMORY_RECLAIM = 2;
    int memoryPolicy;
    /** 最近一次冻结相关退出时间。自动降级后保留到用户重新设置冻结档位。 */
    long lastFreezerExitMs;
    boolean autoDowngraded;
}
