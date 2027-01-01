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
    /** 严格档：限制后台关联唤醒，保留平台 CPU 资格检查。 */
    const int TIER_STRICT = 2;

    String packageName;
    int userId;
    int tier;
    int blockedCount;

    const int MEMORY_DEFAULT = 0;
    const int MEMORY_KEEP = 1;
    const int MEMORY_RECLAIM = 2;
    int memoryPolicy;
    /** 最近一次冻结相关退出时间。自动降级后保留到用户重新设置冻结档位。 */
    long lastFreezerExitMs;
    boolean autoDowngraded;
}
