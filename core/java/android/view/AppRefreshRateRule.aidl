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

/**
 * 单个应用的最高刷新率规则。
 *
 * @hide
 */
@JavaDerive(toString=true)
parcelable AppRefreshRateRule {
    String packageName;
    /** 允许的最高刷新率（Hz），<= 0 表示不限制。 */
    int maxRefreshRate;
}
