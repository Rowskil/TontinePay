package com.example.data

object AppUpdateHelper {

    fun parseVersionSegments(version: String): List<Int> {
        val cleaned = version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore("-")
            .substringBefore("+")
        if (cleaned.isBlank()) return emptyList()
        return cleaned.split(".").map { segment ->
            segment.filter { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    fun compareVersions(a: String, b: String): Int {
        val segA = parseVersionSegments(a)
        val segB = parseVersionSegments(b)
        val maxLen = maxOf(segA.size, segB.size)
        for (i in 0 until maxLen) {
            val valA = segA.getOrElse(i) { 0 }
            val valB = segB.getOrElse(i) { 0 }
            if (valA != valB) return valA.compareTo(valB)
        }
        return 0
    }

    fun isNewerVersion(candidate: String, current: String): Boolean {
        if (candidate.isBlank()) return false
        return compareVersions(candidate, current) > 0
    }

    fun normalizeTag(version: String): String {
        val trimmed = version.trim()
        if (trimmed.isBlank()) return ""
        return if (trimmed.startsWith("v", ignoreCase = true)) {
            "v${trimmed.substring(1)}"
        } else {
            "v$trimmed"
        }
    }

    /**
     * Extracts the target version from update notification document IDs such as:
     * - "app_update_announcement_v1_7_0" -> "v1.7.0"
     * - "app_update_announcement_v1.7.1" -> "v1.7.1"
     * - "update_notif_v1.7.1" -> "v1.7.1"
     * - "update_job_v1.7.1" -> "v1.7.1"
     */
    fun extractTargetVersionFromNotificationId(notificationId: String): String? {
        val id = notificationId.trim()
        val rawSuffix = when {
            id.startsWith("app_update_announcement_") -> id.removePrefix("app_update_announcement_")
            id.startsWith("update_notif_") -> id.removePrefix("update_notif_")
            id.startsWith("update_job_") -> id.removePrefix("update_job_")
            else -> return null
        }
        val normalized = rawSuffix.replace("_", ".")
        val segments = parseVersionSegments(normalized)
        return if (segments.isEmpty()) null else normalizeTag(normalized.removePrefix("v").removePrefix("V"))
    }

    /**
     * Ensures a user already running v1.7.0 never sees a stale notification
     * claiming "v1.7.0 is available" in the notification center or push alerts.
     */
    fun isUpdateNotificationRelevant(notificationId: String, currentAppVersion: String): Boolean {
        val targetVersion = extractTargetVersionFromNotificationId(notificationId) ?: return true
        return isNewerVersion(targetVersion, currentAppVersion)
    }
}
