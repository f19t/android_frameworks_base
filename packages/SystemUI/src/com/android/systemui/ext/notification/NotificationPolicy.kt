/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

/** Pure, bounded rules. Never persist notification text or extracted codes. */
internal object NotificationPolicy {
    enum class Kind { OTP, PICKUP, DELIVERY, RIDE, TIMER, DOWNLOAD }
    data class Detail(val kind: Kind, val value: String? = null)

    private val otp = Regex(
        """(?:验证码|校验码|动态密码|动态码|verification code(?: is)?|one[ -]time code(?: is)?|\botp\b)[\s:：为是码【\[]{0,8}([0-9]{4,8})(?![0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val leadingOtp = Regex("""(?<![0-9])([0-9]{4,8})\s*(?:是您的验证码|is your verification code)""", RegexOption.IGNORE_CASE)
    private val pickup = Regex(
        """(?:取[件餐货]码|提货码|凭码|pickup code)[\s:：为是【\[]{0,8}([a-z0-9]{1,8}(?:[-‐][a-z0-9]{1,8}){0,2})(?![a-z0-9-])""",
        RegexOption.IGNORE_CASE
    )
    private val delivery = Regex("配送中|骑手|外卖已|预计送达|out for delivery", RegexOption.IGNORE_CASE)
    private val ride = Regex("司机|网约车|车牌|已接单.*上车|driver arriving", RegexOption.IGNORE_CASE)
    private val eta = Regex("""\d{1,3}\s*(?:分钟|min\b)|\d{1,2}:\d{2}|\d+(?:\.\d+)?\s*(?:公里|km)""", RegexOption.IGNORE_CASE)
    private val plate = Regex("[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼][A-Z]·?[A-Z0-9]{5,6}")
    private val percent = Regex("""\b\d{1,3}%""")
    private val news = Regex("营销|推广|优惠活动|促销|热点资讯|新闻推送|内容推荐|marketing|promotions|news", RegexOption.IGNORE_CASE)
    private val important = Regex("验证码|校验码|安全|取[餐件货]|支付|扣款|交易|到账|账单|提醒还款|登录|航班|车票|verification|payment|security", RegexOption.IGNORE_CASE)

    fun detail(text: String, timer: Boolean = false, progress: Boolean = false): Detail? {
        val body = text.take(512)
        val code = (otp.find(body) ?: leadingOtp.find(body))?.groupValues?.get(1)
        if (code != null) return Detail(Kind.OTP, code)
        val parcel = pickup.find(body)?.groupValues?.get(1)
        if (parcel != null && parcel.length in 3..18 && parcel.any(Char::isDigit)) {
            return Detail(Kind.PICKUP, parcel)
        }
        return when {
            ride.containsMatchIn(body) -> Detail(Kind.RIDE, (plate.find(body) ?: eta.find(body))?.value)
            delivery.containsMatchIn(body) -> Detail(Kind.DELIVERY, eta.find(body)?.value)
            timer -> Detail(Kind.TIMER, eta.find(body)?.value)
            progress -> Detail(Kind.DOWNLOAD, percent.find(body)?.value)
            else -> null
        }
    }

    private val eligible = setOf(null, "", "promo", "recommendation", "news", "social", "status")

    fun other(category: String?, channel: String, text: String, manual: Boolean?) =
        other(category, channel, manual) { text }

    inline fun other(category: String?, channel: String, manual: Boolean?, preview: () -> String): Boolean {
        if (category !in eligible) return false
        val candidate = manual ?: (category == "promo" || category == "recommendation" ||
            category == "news" || news.containsMatchIn(channel.take(96)))
        if (!candidate) return false
        val text = preview().take(512)
        return !important.containsMatchIn(text) && detail(text) == null
    }
}

/** Summary dismissal can cascade to new children, so a changed group is kept as a unit. */
internal fun <T> confirmedClear(
    live: Collection<T>,
    group: (T) -> String?,
    unchanged: (T) -> Boolean,
): List<T> {
    val keep = mutableSetOf<String>()
    val confirmed = ArrayList<T>()
    for (item in live) {
        if (unchanged(item)) confirmed.add(item) else group(item)?.let(keep::add)
    }
    return if (keep.isEmpty()) confirmed else confirmed.filterNot { group(it) in keep }
}
