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

package android.location;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.os.Bundle;

/**
 * 虚拟定位在应用进程里的部分，用于替换经由谷歌服务等直接通过 Parcel 交付的 {@link Location}。
 *
 * <p>目标坐标在进程启动时随 coreSettings 传入并立即从 Bundle 移除；未启用时所有静态方法直接返回，
 * 不产生额外开销。修改地点后，走谷歌服务定位的应用需重启进程生效。
 *
 * @hide
 */
public final class VirtualLocation {
    public static final String KEY_ACTIVE = "ext_vloc_active";
    public static final String KEY_LAT = "ext_vloc_lat";
    public static final String KEY_LON = "ext_vloc_lon";

    private static volatile boolean sActive;
    private static volatile double sLat;
    private static volatile double sLon;

    private VirtualLocation() {}

    /** 在应用进程 bindApplication 早期调用一次。 */
    public static void init(@Nullable Bundle coreSettings) {
        if (coreSettings == null || !coreSettings.getBoolean(KEY_ACTIVE)) {
            return;
        }
        final double lat = coreSettings.getDouble(KEY_LAT, Double.NaN);
        final double lon = coreSettings.getDouble(KEY_LON, Double.NaN);
        coreSettings.remove(KEY_ACTIVE);
        coreSettings.remove(KEY_LAT);
        coreSettings.remove(KEY_LON);
        if (Double.isNaN(lat) || Double.isNaN(lon)
                || lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) {
            return;
        }
        sLat = lat;
        sLon = lon;
        sActive = true;
    }

    /** 在 {@link Location#CREATOR} 反序列化返回前原地替换坐标。 */
    public static void applyIfNeeded(@NonNull Location location) {
        if (!sActive) {
            return;
        }
        location.setLatitude(sLat);
        location.setLongitude(sLon);
        location.removeAltitude();
        location.removeVerticalAccuracy();
        location.removeMslAltitude();
        location.removeMslAltitudeAccuracy();
        location.removeBearing();
        location.removeBearingAccuracy();
        if (location.hasSpeed()) {
            location.setSpeed(0f);
        }
        location.setMock(false);
        location.setExtras(null);
    }
}
