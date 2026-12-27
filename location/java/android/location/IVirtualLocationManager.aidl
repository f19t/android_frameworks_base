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

import android.location.VirtualLocationRule;
import android.location.VirtualPlace;

/**
 * 虚拟定位的地点和规则，由自己的设置 App 使用。
 *
 * 只允许用平台密钥签名的应用调用。每个用户的数据分开，工作资料和克隆空间归主用户管理。
 * 功能开关不在这里，见 Settings.Secure 的 ext_virtual_location。
 *
 * {@hide}
 */
interface IVirtualLocationManager {
    List<VirtualPlace> getPlaces();

    /** 新建（id 为 0）或修改地点，返回它的 id。参数无效时抛出 IllegalArgumentException。 */
    long savePlace(in VirtualPlace place);

    /** 删除地点，正在使用它的应用恢复真实位置。 */
    void removePlace(long id);

    /** 正在生效的规则，不含已到期的。功能开关关闭时也照常返回。 */
    List<VirtualLocationRule> getRules();

    /** 让应用使用某个地点，覆盖它原有的规则。 */
    void setRule(String packageName, int userId, long placeId, int duration);

    /** 恢复真实位置。 */
    void removeRule(String packageName, int userId);
}
