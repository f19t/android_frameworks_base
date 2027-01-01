/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

/** 只用于已过系统过滤的独立通知。不能按标题、联系人显示名或应用名猜会话。 */
internal data class ThreadKey(
    val user: Int,
    val uid: Int,
    val packageName: String,
    val channel: String,
    val section: Int,
    val conversation: String,
)

internal data class ThreadItem(
    val index: Int,
    val key: ThreadKey,
    val postTime: Long,
    val interacting: Boolean,
)

internal object ConversationPlan {
    fun showTitles(people: Int, alerts: Int) = people > 0 && alerts > 0 && people + alerts > 3

    /** 消息模板的未读数优先。没有未读数时才看本条通知里的消息，不能把历史相加。 */
    fun previewCount(unread: Int, messages: Int): Int =
        if (unread > 0) unread else messages.coerceAtLeast(0)

    /** 在会话原来的第一个位置连续展示，保留所有原始行，避免重新派发通知或丢失回复操作。 */
    fun group(items: List<ThreadItem>): Map<Int, List<Int>> {
        if (items.size < 2) return emptyMap()
        val groups = mutableMapOf<Int, List<Int>>()
        for (members in items.groupBy { it.key }.values) {
            if (members.size < 2 || members.any { it.interacting }) continue
            groups[members.first().index] = members.sortedByDescending { it.postTime }.map { it.index }
        }
        return groups
    }
}
