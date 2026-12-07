package com.toxon.companion.service

import android.app.Notification

/**
 * Decides which status-bar notifications are meaningful to forward to the driving dashboard
 * and filters out noisy system, ongoing, group-summary, or self notifications.
 */
object NotificationFilter {

    private val IGNORED_PACKAGES: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.vending",
        "com.google.android.gms",
        "com.toxon.companion",
        "com.toxon.dashboard",
    )

    private val IGNORED_CATEGORIES: Set<String> = setOf(
        Notification.CATEGORY_TRANSPORT,
        Notification.CATEGORY_SERVICE,
        Notification.CATEGORY_SYSTEM,
        Notification.CATEGORY_PROGRESS,
        Notification.CATEGORY_STATUS,
    )

    fun shouldForward(
        packageName: String,
        isOngoing: Boolean,
        isGroupSummary: Boolean,
        category: String?,
        title: String?,
        text: String?,
    ): Boolean {
        if (packageName in IGNORED_PACKAGES) return false
        if (NavigationNotificationParser.isNavigationPackage(packageName)) return false
        if (isGroupSummary) return false
        if (isOngoing && category != Notification.CATEGORY_CALL) return false
        if (category != null && category in IGNORED_CATEGORIES) return false
        if (title.isNullOrBlank() && text.isNullOrBlank()) return false
        return true
    }
}
