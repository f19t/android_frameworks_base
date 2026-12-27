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

package android.app;

import android.graphics.Rect;

/**
 * 手动标记广告时，屏幕上的应用和它能点的按钮。
 *
 * @hide
 */
@JavaDerive(toString=true)
parcelable AdGuardPage {
    @JavaDerive(toString=true)
    parcelable Button {
        /** 在屏幕上的位置。 */
        Rect bounds;
        /** 系统猜它是关闭按钮，最多一个。 */
        boolean guess;
        /** 区域很大，点了可能会打开广告。 */
        boolean large;
    }

    String packageName;
    int userId;
    /** 这个应用能不能添加。不能时 buttons 为空。 */
    boolean allowed;
    Button[] buttons;
}
