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

/**
 * 一个应用的空白通行证状态。available、blank 和 granted 都是 ITEM_* 的组合。
 *
 * @hide
 */
@JavaDerive(toString=true)
parcelable BlankPassApp {
    /** 通讯录，含 SIM 卡联系人和账号名。 */
    const int ITEM_CONTACTS = 1;
    const int ITEM_CALL_LOG = 2;
    const int ITEM_SMS = 4;
    const int ITEM_CALENDAR = 8;
    /** 手机号、SIM 卡列表和通话状态。 */
    const int ITEM_PHONE = 16;
    /** 当作没有插卡。 */
    const int ITEM_NO_SIM = 32;
    /** 相册，只能看到用户选定的照片和应用自己存的。 */
    const int ITEM_PHOTOS = 64;
    /** 已安装的应用。 */
    const int ITEM_APPS = 128;
    const int ITEM_CLIPBOARD = 256;
    const int ITEM_MICROPHONE = 512;
    /** 步数和心率。 */
    const int ITEM_BODY = 1024;
    /** 相机（打开后输出黑画面，配合 frameworks/av）。 */
    const int ITEM_CAMERA = 2048;

    /** 不需要权限就能读的项目，每个应用都有。关闭空白后立即恢复真实。 */
    const int ITEMS_WITHOUT_PERMISSION = 32 + 128 + 256;

    /** ITEM_* 的数量，readCounts 下标为 Integer.numberOfTrailingZeros(itemFlag)。 */
    const int ITEM_COUNT = 12;

    String packageName;
    int userId;
    /** 应用会用到的项目。 */
    int available;
    /** 正在给空白的项目。功能开关关闭时仍然保留，只是不生效。 */
    int blank;
    /** 应用已经拿到权限的项目，不含不需要权限的。 */
    int granted;
    /** 各项数据被拦截的读取次数（按 1 秒窗口防抖）。 */
    int[] readCounts;
}
