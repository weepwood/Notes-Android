package com.weepwood.yuquecapture

object UpdatePolicy {
    const val REPOSITORY = "weepwood/Notes-Android"
    const val APK_NAME = "Notes.apk"
    private val pattern = Regex("^v?(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})$")
    private fun parts(version: String): List<Int>? =
        pattern.matchEntire(version)?.groupValues?.drop(1)?.map { it.toInt() }

    fun isNewer(current: String, remote: String): Boolean {
        // Only the installed build may have our local development suffix.
        val a = parts(current.removeSuffix("-dev")) ?: return false
        val b = parts(remote) ?: return false
        for (i in 0..2) if (a[i] != b[i]) return b[i] > a[i]
        return current.endsWith("-dev")
    }

    fun releaseUrl(tag: String): String? =
        if (tag.startsWith("v") && parts(tag) != null)
            "https://github.com/$REPOSITORY/releases/tag/$tag" else null

    fun assetUrl(tag: String): String? =
        if (releaseUrl(tag) != null)
            "https://github.com/$REPOSITORY/releases/download/$tag/$APK_NAME" else null
}
