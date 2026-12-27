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
 * 虚拟定位的一个常用地点。
 *
 * {@hide}
 */
@JavaDerive(toString=true)
parcelable VirtualPlace {
    /** 新建时为 0，由系统分配。 */
    long id;
    String name;
    /** 说明，可以为空字符串。 */
    String description;

    /** 应用会收到的坐标，标准坐标（WGS-84）。 */
    double latitude;
    double longitude;

    /** 用户填写的原始坐标和来源，只供编辑页显示，系统不解释。 */
    double inputLatitude;
    double inputLongitude;
    int inputSource;
}
