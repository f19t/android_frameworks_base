/* SPDX-License-Identifier: Apache-2.0 */
package com.android.server.clipboard;

import java.util.regex.Pattern;

final class HistoryFilter {
    private static final Pattern CODE = Pattern.compile(
            "(?i)验证码|驗證碼|校验码|动态码|动态口令|一次性密码|安全码|\\b(?:otp|pin|passcode|"
            + "verification code|security code|one.time (?:password|code))\\b"
            + "|(?<!\\p{Nd})\\p{Nd}{4,8}(?!\\p{Nd})|^\\s*\\p{Nd}{2,4}[- ]\\p{Nd}{2,4}\\s*$");

    private HistoryFilter() {}

    static boolean accepts(String text) {
        return !text.isBlank() && text.length() <= 4096 && !CODE.matcher(text).find();
    }
}
