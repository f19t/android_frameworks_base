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

package android.location;

/**
 * 一个应用正在使用的虚拟地点。
 *
 * {@hide}
 */
@JavaDerive(toString=true)
parcelable VirtualLocationRule {
    /** 直到改回真实位置。 */
    const int DURATION_ALWAYS = 0;
    /** 1 小时。 */
    const int DURATION_HOUR = 1;
    /** 到应用退出为止。 */
    const int DURATION_ONCE = 2;

    String packageName;
    int userId;
    long placeId;
    int duration;
    /** 到期时间，System.currentTimeMillis()；只有 DURATION_HOUR 有值，其他为 0。 */
    long expiresAt;
}
