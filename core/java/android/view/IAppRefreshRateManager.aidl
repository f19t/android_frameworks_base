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

package android.view;

import android.view.AppRefreshRateRule;

/**
 * 分应用刷新率上限管理接口。只允许系统和用平台密钥签名的应用调用。
 *
 * @hide
 */
interface IAppRefreshRateManager {
    /** 返回已保存的所有分应用刷新率规则。 */
    List<AppRefreshRateRule> getRules();

    /**
     * 设置指定应用的最高刷新率（Hz）。传入 <= 0 表示清除限制、跟随系统。
     */
    void setPackageMaxRefreshRate(String packageName, int maxRefreshRate);

    /** 返回主屏当前分辨率下可选的刷新率档位（Hz，升序去重）。 */
    int[] getSupportedRefreshRates();
}
