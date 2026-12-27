package com.weepwood.yuquecapture

import android.content.Context
import android.content.pm.ShortcutManager

internal fun receiptProgress(ctx: Context) {
    Store(ctx).use { store ->
        fun claim(id: String) {
            store.add(id,"original")
            check(store.transition(id,"pending","sending"))
        }
        claim("unknown")
        store.finishUpload("unknown",UploadResult(UploadState.UNCERTAIN))
        check(store.confirmUncertain("unknown",1))
        store.applyCloudPage(listOf(CloudNote(1,"edited",7)),emptySet(),true,false)
        check(store.syncOverview().confirmedAt == null)
        claim("collision")
        check(store.finishUpload("collision",UploadResult(UploadState.SENT,1)) == UploadState.UNCERTAIN)
        check(store.syncOverview().confirmedAt == null)
        claim("uploaded")
        check(store.finishUpload("uploaded",UploadResult(UploadState.SENT,2)) == UploadState.SENT)
        val stamp = checkNotNull(store.syncOverview().confirmedAt)
        check(stamp > 0)
        claim("blocked")
        store.finishUpload("blocked",SyncPolicy.classify(422))
        check(store.syncOverview().confirmedAt == stamp)
        claim("interrupted")
        store.writableDatabase.execSQL("""CREATE TRIGGER fail_progress BEFORE INSERT ON upload_progress
            BEGIN SELECT RAISE(ABORT,'simulated failure'); END""")
        check(runCatching { store.finishUpload("interrupted",UploadResult(UploadState.SENT,3)) }.isFailure)
        check(store.find("interrupted")?.state == "sending")
        store.recoverInterrupted()
        check(!store.hasPending() && store.find("interrupted")?.state == "uncertain")
        check(store.syncOverview().confirmedAt == stamp)
    }
    Store(ctx).use { check(it.syncOverview().confirmedAt != null) }
}

internal fun undoLocalRemoval(ctx: Context) {
    Store(ctx).use { store ->
        store.add("lost","original")
        check(!store.restoreLocal("lost"))
        check(store.transition("lost","pending","sending"))
        check(store.transition("lost","sending","uncertain",receiptId = 123))
        val saved = checkNotNull(store.find("lost"))
        check(store.removeLocal("lost","uncertain") && store.list().isEmpty())
        check(store.restoreLocal("lost") && !store.restoreLocal("lost"))
        check(store.find("lost") == saved.copy(state = "restored") && !store.hasPending())
        check(!store.confirmUncertain("lost",123))
        store.add("limit","failed")
        SyncDrain.run(store,{ SyncPolicy.classify(429) },{ false },1)
        check(store.removeLocal("limit","blocked") && store.restoreLocal("limit"))
        check(store.queuePaused() && store.retryBlocked(RetryClass.LIMIT) == 0)
        check(!store.hasPending() && store.list().all { it.state == "restored" })
        store.add("tracked","retained original")
        check(store.transition("tracked","pending","sending"))
        check(store.transition("tracked","sending","sent",99))
        store.observeRemote(mapOf(99L to RemotePresence.UNAVAILABLE))
        check(!store.restoreLocal("tracked"))
        check(store.removeLocal("tracked","remote_missing") && store.restoreLocal("tracked"))
        store.applyCloudPage(listOf(CloudNote(99,"edited online",2)),emptySet(),true,false)
        val rows = FeedModel.merge(store.list(),store.cachedCloud())
        check(rows.single { it.localId == "tracked" }.let { it.body == "retained original" && it.cloudId == null })
        check(rows.single { it.cloudId == 99L }.body == "edited online")
        check(store.search("retained",SearchScope.LOCAL).previews.single().key == "local:tracked")
        check(!store.hasPending() && store.find("tracked")?.remoteId == 99L)
    }
}

internal fun shortcutPackage(ctx: Context) {
    val shortcut = ctx.getSystemService(ShortcutManager::class.java).manifestShortcuts.single { it.id == "capture" }
    val target = checkNotNull(shortcut.intent?.component)
    check(target.packageName == ctx.packageName && target.className == CaptureActivity::class.java.name)
}

internal fun staleEditor(ctx: Context) {
    val id = DraftJournal.read(ctx).id
    check(DraftJournal.update(ctx,id,"draft",expected = ""))
    DraftJournal.share(ctx,"from elsewhere",false)
    check(!DraftJournal.update(ctx,id,"stale edit",expected = "draft"))
    check(!DraftJournal.begin(ctx,id,"draft"))
    val latest = DraftJournal.read(ctx).body
    check(latest == "draft\n\nfrom elsewhere")
    DraftJournal.share(ctx,"later",true)
    check(!DraftJournal.begin(ctx,id,latest))
    val recovered = DraftJournal.recover(ctx)
    check(recovered.body == "$latest\n\nlater")
    check(DraftJournal.begin(ctx,id,recovered.body))
    check(!DraftJournal.update(ctx,id,"late",expected = recovered.body))
    check(!DraftJournal.begin(ctx,id,recovered.body))
    DraftJournal.persist(ctx,id,recovered.body)
    Store(ctx).use { check(it.list().single().body == recovered.body) }
}

/** One large paste or cache entry must not make every other record unreadable. */
internal fun largeLocalText(ctx: Context) {
    val body = "这是一段很长的记录。".repeat(84_000) + "🌿 尾行"
    Store(ctx).use { store ->
        store.add("large",body)
        store.add("small","remains visible")
        store.writableDatabase.execSQL("UPDATE notes SET created=1 WHERE id='large'")
        check(store.find("large")?.body == body)
        check(store.list().associate { it.id to it.body } == mapOf("large" to body, "small" to "remains visible"))
        val repository = FeedRepository(ctx)
        val snapshot = repository.read(emptyList())
        check(snapshot.local.single { it.id == "large" }.body == body.take(CARD_CHARS + 1))
        check(snapshot.local.single { it.id == "small" }.body == "remains visible")
        check(repository.detail("local:large")?.body == body && !snapshot.connected)
        check(store.next()?.body == body)
        var sent = 0
        SyncDrain.run(store, {
            sent++
            check(it == body || it == "remains visible")
            UploadResult(UploadState.UNCERTAIN)
        }, { false }, 20)
        check(sent == 1)
        check(store.reviewPage(false).rows.single().body == body)
        val card = store.reviewPage(false,preview = true).rows.single()
        check(card == store.reviewPreview("large") && card.body == body.take(CARD_CHARS + 1))
        check(store.removeLocal(card.id,"uncertain"))
        val hidden = store.reviewPage(true,preview = true).rows.single()
        check(hidden.body == card.body && hidden.state == "discarded")
        check(store.find(hidden.id)?.body == body)
        check(store.restoreLocal(hidden.id) && store.find(hidden.id)?.body == body)
    }
}

internal fun largeCacheText(ctx: Context) {
    val body = "abc".repeat(800_000) + "🍀"
    val notes = listOf(CloudNote(1,body,1,listOf(NoteMark(0,2,"bold"))),CloudNote(2,"small",2))
    Store(ctx).use { store ->
        store.cacheCloud(notes)
        check(store.cachedCloud() == notes.reversed())
        store.add("local","text")
        check(store.find("local")?.body == "text")
    }
}

internal fun atomicFeedCache(ctx: Context) {
    Store(ctx).use { store ->
        val first = CloudNote(1,"offline",1,pinned = true)
        val next = CloudNote(2,"new",3)
        store.cacheCloud(listOf(first))
        store.add("bound","original")
        check(store.transition("bound","pending","sending"))
        check(store.transition("bound","sending","sent",1L))
        val db = store.writableDatabase
        db.execSQL("""CREATE TRIGGER fail_state BEFORE UPDATE OF state ON notes
            BEGIN SELECT RAISE(ABORT,'simulated write failure'); END""")
        check(runCatching { store.applyCloudPage(listOf(next),setOf(1L),true,false) }.isFailure)
        check(runCatching { FeedRepository(ctx).observe(mapOf(1L to RemotePresence.DELETED)) }.isFailure)
        check(store.cachedCloud() == listOf(first) && store.find("bound")?.state == "sent")
        db.execSQL("DROP TRIGGER fail_state")
        store.applyCloudPage(listOf(next),emptySet(),first = true,more = true)
        check(store.cachedCloud() == listOf(next,first.copy(pinned = false)))
        store.applyCloudPage(emptyList(),setOf(1L),first = false,more = false)
        check(store.cachedCloud() == listOf(next) && store.find("bound")?.state == "remote_deleted")
        check(store.find("bound")?.body == "original" && !store.hasPending())
    }
}
