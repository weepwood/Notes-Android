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
    state in setOf("pending","blocked","uncertain","remote_missing","remote_deleted","restored")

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

// Official MCP uses offset/limit. Only ordinary wire rows consume this cursor.
internal fun notesPagePath(offset: Int): String {
    require(offset >= 0)
    return "/notes?offset=$offset&limit=20"
}

internal class NotesCursor {
    var offset = 0
        private set
    var more = true
        private set
    private val seen = hashSetOf<Long>()

    // A failed request never calls accept. A repeated page must not skip unseen rows.
    fun accept(ids: List<Long>, hasMore: Boolean): Boolean {
        if (!more || ids.size > Int.MAX_VALUE - offset) return false
        if ((ids.isNotEmpty() || hasMore) && ids.all { it in seen }) return false
        seen.addAll(ids)
        offset += ids.size
        more = hasMore
        return true
    }
}

/** Main-thread coordinator: one active check and at most one latest-generation handoff. */
internal class PresenceSweeps {
    private var active: Int? = null
    private var queued: Int? = null

    fun start(generation: Int): Boolean {
        if (active != null) {
            if (active != generation) queued = generation
            return false
        }
        active = generation
        return true
    }

    fun finish(generation: Int, current: Int): Int? {
        if (generation != active) return null
        active = null
        val next = queued
        queued = null
        return next?.takeIf { it == current }
    }
}

internal fun freshChecks(start: Int, current: Int, listed: Set<Long>,
                         observations: Map<Long,RemotePresence>): Map<Long,RemotePresence> =
    if (start != current) emptyMap() else observations.filterKeys { it !in listed }
