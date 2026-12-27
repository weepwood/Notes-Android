package com.weepwood.yuquecapture

import android.content.Context

/** Isolated SQLite fixtures only. No preferences, Android Keystore, network or WorkManager. */
internal fun retryConsent(ctx: Context) {
    Store(ctx).use { s ->
        val initial = s.accountSnapshot()
        s.activateAccount(initial,42,"sealed",false,false)
        fun refuse(id: String, code: Int) {
            s.add(id,"body")
            check(s.transition(id,"pending","sending"))
            check(s.finishUpload(id,SyncPolicy.classify(code)) == UploadState.BLOCKED)
        }
        refuse("first",401)
        val shown = s.syncOverview().batches.single()
        check(shown.paused == setOf(401) && shown.refused == mapOf("first" to 401))
        check(s.removeLocal("first","blocked"))
        refuse("replacement",401)
        val changed = runCatching { s.retryBlocked(RetryClass.AUTH,shown) }
        check(changed.exceptionOrNull() is QueueChanged && s.queuePaused())
        check(s.find("replacement")?.state == "blocked" && !s.hasPending())
        val next = s.syncOverview().batches.single()
        refuse("independent",429)
        check(s.retryBlocked(RetryClass.AUTH,next) == 1)
        check(s.find("replacement")?.state == "pending" && s.pausedCodes() == setOf(429))
        check(s.removeLocal("independent","blocked"))
        val paused = s.syncOverview().batches.single()
        check(paused.refused.isEmpty() && paused.available)
        check(s.retryBlocked(RetryClass.LIMIT,paused) == 0 && !s.queuePaused())
        check(!s.syncOverview().retryEnabled && s.syncOverview().removed == 2)
        check(s.find("independent")?.state == "discarded")
    }
}

internal fun accountMigration(ctx: Context) {
    check(ctx.packageName == "com.weepwood.yuquecapture.debug")
    ctx.openOrCreateDatabase("capture.db",Context.MODE_PRIVATE,null).use { db ->
        db.execSQL("CREATE TABLE notes(id TEXT PRIMARY KEY,body TEXT NOT NULL,created INTEGER NOT NULL,state TEXT NOT NULL,remote_id INTEGER,failure_code INTEGER,diagnostic TEXT,receipt_id INTEGER,receipt_slug TEXT,response_shape TEXT)")
        db.execSQL("CREATE TABLE cloud_cache(id INTEGER PRIMARY KEY,body TEXT NOT NULL,created INTEGER NOT NULL,marks TEXT NOT NULL DEFAULT '[]')")
        db.execSQL("CREATE TABLE sync_reconciliation(note_id TEXT PRIMARY KEY,remote_id INTEGER NOT NULL UNIQUE,confirmed_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE remote_presence(remote_id INTEGER PRIMARY KEY,checked_at INTEGER NOT NULL,presence TEXT NOT NULL)")
        db.execSQL("INSERT INTO cloud_cache(id,body,created) VALUES(41,'cached',1)")
        db.execSQL("INSERT INTO sync_reconciliation VALUES('manual',7,1)")
        db.execSQL("INSERT INTO notes(id,body,created,state,remote_id) VALUES" +
            "('manual','original',1,'sent',7),('duplicate','other',2,'sent',7)," +
            "('a','one',3,'sent',8),('b','two',4,'sent',8),('waiting','private',5,'pending',NULL)")
        db.execSQL("INSERT INTO notes(id,body,created,state,failure_code) VALUES('limit','rate limited',6,'blocked',429)")
        db.version = 8
    }
    Store(ctx).use { s ->
        val snapshot = s.accountSnapshot(true)
        check(snapshot.binding == LibraryBinding(null,true) && snapshot.pending == listOf("waiting"))
        check(runCatching { s.activateAccount(snapshot,7,"sealed",false,true) }.isFailure)
        check(s.accountSnapshot().binding.owner == null && s.find("waiting")?.state == "pending")
        check(s.cachedCloud().single().let { it.id == 41L && !it.pinned })
        check(s.find("manual")?.remoteId == 7L && s.find("duplicate")?.receiptId == 7L)
        for (id in listOf("duplicate","a","b")) {
            val row = checkNotNull(s.find(id))
            check(row.state == "uncertain" && row.remoteId == null)
            check(row.diagnostic == UploadDiagnostic.CONFLICTING_RECEIPT)
        }
        check(s.find("a")?.body == "one" && s.find("b")?.body == "two")
        check(s.queuePaused() && s.removeLocal("limit","blocked") && s.queuePaused())
        check(runCatching { s.activateAccount(snapshot,7,"sealed",true,false) }.isFailure)
        s.activateAccount(snapshot,7,"sealed",true,true)
        check(s.accountSnapshot().binding.authorizes(7))
        check(runCatching { s.activateAccount(snapshot,8,"stale",true,true) }.isFailure)
    }
    Store(ctx).use { s ->
        val stored = s.accountSnapshot()
        check(stored.binding.owner == 7L && stored.cipher == "sealed")
        check(runCatching { s.activateAccount(stored,8,"wrong",true,true) }.isFailure)
        s.activateAccount(stored,7,"rotated",true,false)
        check(s.accountSnapshot().cipher == "rotated" && s.queuePaused())
    }
}

internal fun accountClaims(ctx: Context) {
    check(ctx.packageName == "com.weepwood.yuquecapture.debug")
    Store(ctx).use { s ->
        val initial = s.accountSnapshot(true)
        check(initial.binding == LibraryBinding(null,false))
        s.add("manual","human")
        check(runCatching { s.activateAccount(initial,7,"sealed",false,true) }.isFailure)
        check(s.accountSnapshot().binding.owner == null)
        check(s.transition("manual","pending","sending"))
        check(s.transition("manual","sending","uncertain"))
        s.add("first","queued")
        var posts = 0
        SyncDrain.run(s, {
            posts++
            check(s.confirmUncertain("manual",7)) // A POST is in flight while a manual link wins.
            UploadResult(UploadState.SENT,7)
        }, { false },20)
        val other = checkNotNull(s.find("first"))
        check(other.state == "uncertain" && other.remoteId == null && other.receiptId == 7L)
        check(other.diagnostic == UploadDiagnostic.CONFLICTING_RECEIPT && other.body == "queued")
        check(!s.confirmUncertain("first",7))
        check(s.find("manual")?.remoteId == 7L && !s.hasPending())
        SyncDrain.run(s,{ posts++; error("duplicate") },{false},20)
        check(posts == 1)
        check(s.confirmUncertain("first",8))
        check(s.sentCreationTimes(emptyList()).isEmpty())
        check(s.sentCreationTimes((1L..1200L).toList()).keys == setOf(7L,8L))
        s.cacheCloud(listOf(CloudNote(7,"pinned",1,pinned=true)))
        check(s.cachedCloud().single().pinned)
    }
}

internal fun accountPause(ctx: Context) {
    check(ctx.packageName == "com.weepwood.yuquecapture.debug")
    Store(ctx).use { s ->
        s.add("failed","failed")
        s.add("later","later")
        SyncDrain.run(s, { SyncPolicy.classify(401) }, {false},20)
        val failed = s.list().single { it.state == "blocked" }
        check(s.removeLocal(failed.id,"blocked"))
        check(s.queuePaused() && s.hasPending() && s.pausedCodes() == setOf(401))
        check(s.retryBlocked(RetryClass.LIMIT) == 0 && s.queuePaused())
        SyncDrain.run(s,{ error("queue should stay paused") },{false},20)
        check(s.hasPending())
        check(s.retryBlocked(RetryClass.AUTH) == 0 && !s.queuePaused())
        check(s.find(failed.id)?.state == "discarded")
        s.writableDatabase.execSQL("INSERT INTO notes(id,body,created,state) VALUES" +
            "('old-one','one',1,'blocked'),('old-two','two',2,'blocked'),('unknown','three',3,'uncertain')")
        check(s.retryBlocked(RetryClass.AUTH) == 0)
        val first = checkNotNull(s.legacyRefusal())
        check(first.id == "old-one")
        check(s.legacyRefusal(Store.ReviewKey(first.created,first.id))?.id == "old-two")
        check(s.retryLegacyRefusal("old-one") && !s.retryLegacyRefusal("old-one"))
        check(!s.retryLegacyRefusal("unknown") && s.find("unknown")?.state == "uncertain")
        check(s.find("old-two")?.state == "blocked")
    }
}
