package com.weepwood.yuquecapture

internal enum class RemotePresence { PRESENT, DELETED, UNAVAILABLE, UNKNOWN }
internal fun remotePresence(code: Int, identityMatches: Boolean = false, deleted: Boolean = false): RemotePresence =
    when {
        code == 200 && identityMatches -> if(deleted) RemotePresence.DELETED else RemotePresence.PRESENT
        code == 410 -> RemotePresence.UNAVAILABLE
        code == 404 -> RemotePresence.UNAVAILABLE
        else -> RemotePresence.UNKNOWN
    }

internal fun stateAfterObservation(state: String,presence: RemotePresence): String =
    if(state !in setOf("sent","remote_missing","remote_deleted")) state else when(presence) {
        RemotePresence.PRESENT -> "sent"
        RemotePresence.DELETED -> "remote_deleted"
        RemotePresence.UNAVAILABLE -> if(state=="remote_deleted") state else "remote_missing"
        RemotePresence.UNKNOWN -> state
    }

internal fun canRemoveLocal(state: String): Boolean =
    state in setOf("pending","blocked","uncertain","remote_missing","remote_deleted")

// A numeric cast would silently turn e.g. 7.9 into a different note's ID.
internal fun strictRemoteId(value: Any?): Long? = when(value) {
    is Int -> value.toLong()
    is Long -> value
    is String -> value.takeIf { it.matches(Regex("[1-9][0-9]{0,18}")) }?.toLongOrNull()
    else -> null
}?.takeIf { it > 0 }

/** Missing / JSON null means active. A malformed marker is not restoration evidence. */
internal fun markerPresence(marker: Any?): RemotePresence {
    if (marker == null) return RemotePresence.PRESENT
    if (marker !is String) return RemotePresence.UNKNOWN
    return try {
        java.time.OffsetDateTime.parse(marker)
        RemotePresence.DELETED
    } catch (_: java.time.format.DateTimeParseException) {
        if (runCatching { java.time.Instant.parse(marker) }.isSuccess)
            RemotePresence.DELETED else RemotePresence.UNKNOWN
    }
}

// Yuque CLI specifies page; the official MCP adapter documents offset on the wire.
// Preserve the existing contract until an isolated account confirms cursor behavior.
internal fun notesPagePath(page: Int): String {
    require(page > 0)
    return "/notes?page=$page&limit=20"
}
