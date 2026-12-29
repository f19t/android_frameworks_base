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
    /** 严格档：退到后台宽限期后即便挂着前台服务也冻结（保留播放/通话/导航/录音/下载/小窗等豁免）。 */
    const int TIER_STRICT = 2;

    String packageName;
    int userId;
    int tier;
    int blockedCount;
}
