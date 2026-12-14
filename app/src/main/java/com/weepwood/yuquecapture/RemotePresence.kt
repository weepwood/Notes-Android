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
