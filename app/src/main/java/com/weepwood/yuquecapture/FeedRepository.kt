package com.weepwood.yuquecapture

import android.content.Context

/** No network work here. The feed can be drawn entirely from one local read on first launch. */
internal class FeedRepository(private val context: Context) {
    class Snapshot(
        val local: List<LocalNote>, val cache: List<CloudNote>, val times: Map<Long,Long>,
        val connected: Boolean
    )

    fun read(visible: List<Long>): Snapshot = Store(context).use { store ->
        val cache = if (visible.isEmpty()) store.cachedCloud() else emptyList()
        val ids = visible.ifEmpty { cache.map { it.id } }
        Snapshot(store.timelineRows(),cache,store.sentCreationTimes(ids),store.accountSnapshot().binding.owner != null)
    }

    fun local() = Store(context).use { it.timelineRows() }

    fun detail(key: String) = Store(context).use { it.searchDetail(key) }

    fun commit(notes: List<CloudNote>, deleted: Set<Long>, first: Boolean, more: Boolean) =
        Store(context).use { store ->
            store.applyCloudPage(notes,deleted,first,more)
            store.timelineRows() to store.sentCreationTimes(notes.map { it.id })
        }

    fun observe(observations: Map<Long,RemotePresence>) = Store(context).use { store ->
        store.observeRemote(observations)
        store.timelineRows()
    }
}

internal class CredentialUnavailable : IllegalStateException()
