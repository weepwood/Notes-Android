package com.weepwood.yuquecapture

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle

/** Use separate files even when a developer already has notes in the debug APK. */
private class FixtureContext(base: Context) : ContextWrapper(base) {
    private fun fixture(name: String) = "reliability_fixture_$name"
    override fun getApplicationContext(): Context = this
    override fun getSharedPreferences(name: String, mode: Int) =
        baseContext.getSharedPreferences(fixture(name), mode)
    override fun getDatabasePath(name: String) = baseContext.getDatabasePath(fixture(name))
    override fun deleteDatabase(name: String) = baseContext.deleteDatabase(fixture(name))
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
        baseContext.openOrCreateDatabase(fixture(name), mode, factory)
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
                                      errorHandler: DatabaseErrorHandler?) =
        baseContext.openOrCreateDatabase(fixture(name), mode, factory, errorHandler)

    fun reset() {
        deleteDatabase("capture.db")
        check(getSharedPreferences("draft", MODE_PRIVATE).edit().clear().commit())
        check(getSharedPreferences("credentials", MODE_PRIVATE).edit().clear().commit())
    }
}

/** Synthetic fixtures only. Never targets the production package or connects to Yuque. */
class ReliabilityRunner : Instrumentation() {
    private var interruption: String? = null
    private var localIssuer: Bundle? = null
    private var scale = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        interruption = arguments?.getString("interruption")
        scale = arguments?.getString("markdown-scale")=="yes"
        if (arguments?.containsKey("oauth-port")==true) localIssuer=arguments
        start()
    }
    override fun onStart() {
        val report = Bundle()
        if (targetContext.packageName != "com.weepwood.yuquecapture.debug") {
            report.putString("stream","\nRefused non-test package\n")
            finish(Activity.RESULT_CANCELED,report)
            return
        }
        val ctx = FixtureContext(targetContext)
        if (scale) {
            val result=runCatching {
                gitScale(ctx) { message -> sendStatus(1,Bundle().apply { putString("stream",message) }) }
            }
            val error=result.exceptionOrNull()
            val location=error?.stackTrace?.firstOrNull { it.className.startsWith("com.weepwood.") }
            report.putString("stream",if (error==null) "PASS markdown-scale" else
                "FAIL markdown-scale ${error.javaClass.simpleName} at $location")
            finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,report)
            return
        }
        localIssuer?.let { options ->
            val result = runCatching {
                testBroker(ctx,options.getString("oauth-port")!!.toInt(),options.getString("oauth-cert")!!)
            }
            val error = result.exceptionOrNull()
            val location = error?.stackTrace?.firstOrNull { it.className.startsWith("com.weepwood.") }
            report.putString("stream",if (error==null) "PASS oauth-loopback" else
                "FAIL oauth-loopback ${error.javaClass.simpleName} at $location")
            finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,report)
            return
        }
        interruption?.let { phase ->
            val result = runCatching {
                if (phase.startsWith("recover-")) {
                    verifyInterruption(ctx,phase.removePrefix("recover-"))
                    ctx.reset()
                } else {
                    ctx.reset()
                    awaitInterruption(ctx,phase) {
                        sendStatus(1,Bundle().apply { putString("stream","READY $phase") })
                    }
                }
            }
            report.putString("stream",if (result.isSuccess) "PASS $phase" else
                "FAIL $phase: ${result.exceptionOrNull()?.javaClass?.simpleName}")
            finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,report)
            return
        }
        val tests = listOf<Pair<String,() -> Unit>>(
            "migration-v1" to { migration(ctx,1) },
            "migration-v2" to { migration(ctx,2) },
            "migration-v3" to { migration(ctx,3) },
            "migration-v4" to { migration(ctx,4) },
            "migration-v5" to { migration(ctx,5) },
            "migration-v6" to { migration(ctx,6) },
            "migration-v7" to { migration(ctx,7) },
            "migration-v8" to { migration(ctx,8) },
            "migration-v9" to { migration(ctx,9) },
            "receipt-progress" to { receiptProgress(ctx) },
            "account-migration" to { accountMigration(ctx) },
            "account-claims" to { accountClaims(ctx) },
            "keystore-binding-and-rotation" to { bindingAndRotation(ctx) },
            "account-pause" to { accountPause(ctx) },
            "retry-consent" to { retryConsent(ctx) },
            "remote-removal" to { remoteRemoval(ctx) },
            "undo-local-removal" to { undoLocalRemoval(ctx) },
            "slug-receipt" to { slugReceipt(ctx) },
            "create-receipt" to { receipt(ctx) },
            "manual-reconciliation" to { reconcile(ctx) },
            "long-review-comparison" to { longComparison(ctx) },
            "durable-queue" to { queue(ctx) },
            "unresolved-history-budget" to { historyBudget(ctx) },
            "partial-cache" to { cache(ctx) },
            "large-local-text" to { largeLocalText(ctx) },
            "large-cache-text" to { largeCacheText(ctx) },
            "atomic-feed-cache" to { atomicFeedCache(ctx) },
            "draft-recovery" to { draft(ctx) },
            "stale-editor" to { staleEditor(ctx) },
            "shortcut-package" to { shortcutPackage(ctx) },
            "offline-interruption" to { offline(ctx) },
            "local-review-pagination" to { localReviewPagination(ctx) },
            "deep-review-pagination" to { deepReviewPagination(ctx) },
            "offline-search" to { searchContracts(ctx) },
            "search-pagination" to { searchPagination(ctx) },
            "feed-wire-contract" to { feedWireContract() },
            "https-post-and-recovery" to { postAndRecovery(ctx) },
            "https-rejection-and-resume" to { rejectionAndResume(ctx) },
            "https-read-only-receipt" to { readOnlyReceipt(ctx) },
            "https-invalid-read" to { invalidRead() },
            "update-metadata" to { updateMetadata() },
            "https-invalid-acknowledgment" to { invalidAcknowledgment(ctx) },
            "backup-round-trip" to { archiveRoundTrip(ctx) },
            "private-input-mask" to { privateInputMask(ctx) },
            "backup-v1-interoperability" to { archiveInteroperability(ctx) },
            "backup-capacity" to { archiveCapacity(ctx) },
            "backup-restore-local-only" to { restoreLocalOnly(ctx) },
            "backup-transaction-rolls-back" to { restoreRollsBack() }
        ) + githubChecks(ctx)
        val messages = mutableListOf<String>()
        var failed = 0
        for((name,test) in tests) {
            try {
                ctx.reset()
                sendStatus(1,Bundle().apply { putString("stream","RUN $name\n") })
                test()
                messages.add("PASS $name")
            } catch(t: Throwable) {
                failed++
                val origin = t.stackTrace.firstOrNull { it.className.startsWith("com.weepwood.") }
                messages.add("FAIL $name: ${t.javaClass.simpleName} at $origin")
            }
        }
        ctx.reset()
        report.putString("stream","\n"+messages.joinToString("\n")+"\nReliability: ${tests.size-failed}/${tests.size} passed\n")
        finish(if(failed==0) Activity.RESULT_OK else Activity.RESULT_CANCELED,report)
    }
    private fun privateInputMask(ctx: Context) {
        var failure: Throwable? = null
        runOnMainSync {
            failure = runCatching {
                val field = android.widget.EditText(ctx).apply { privateInput() }
                check(!field.isSaveEnabled && !field.isImportantForAutofill)
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    check(field.importantForContentCapture == android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO)
                }
                check(field.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
                check(field.transformationMethod is android.text.method.PasswordTransformationMethod)
                check(field.createAccessibilityNodeInfo().isPassword)
            }.exceptionOrNull()
        }
        failure?.let { throw it }
    }

    private fun longComparison(ctx: Context) {
        val original = LocalNote("local","📝手记\n".repeat(50000) + "原文结尾","uncertain",null,123L)
        val cloud = CloudNote(999L,"开始\n" + "字".repeat(800000) + "云端结尾",456L)
        val rows = ReviewComparison(ctx,original,cloud)
        check((1 until rows.remoteHeader).joinToString("") { rows.getItem(it) } == original.body)
        check((rows.remoteHeader + 1 until rows.count - 1).joinToString("") { rows.getItem(it) } == cloud.body)
        var failure: Throwable? = null
        runOnMainSync {
            failure = runCatching {
                val reader = rows.reader()
                val exact = android.view.View.MeasureSpec.EXACTLY
                reader.measure(android.view.View.MeasureSpec.makeMeasureSpec(940,exact),
                    android.view.View.MeasureSpec.makeMeasureSpec(840,exact))
                reader.layout(0,0,940,840)
                check(reader.childCount in 1..6)
                check(rows.getItem(0).startsWith("本地") && rows.getItem(rows.remoteHeader).startsWith("语雀"))
                check((reader.getChildAt(1) as android.widget.TextView).isTextSelectable)
                check(rows.getItem(rows.count - 1).contains("不发送"))
            }.exceptionOrNull()
        }
        failure?.let { throw it }
    }

    private fun restoreLocalOnly(ctx: Context) {
        Store(ctx).use { store ->
            store.add("known", "newer local copy")
            check(store.transition("known", "pending", "sending"))
            check(store.transition("known", "sending", "sent", 99))
        }
        val records = listOf(
            BackupRecord("known", "original backup copy", 10, "pending"),
            BackupRecord("pending-note", "not uploaded", 11, "uncertain"),
            BackupRecord("draft:synthetic", "unfinished draft", 0, "draft"),
            BackupRecord("discarded-note", "hidden original", 12, "remote_deleted")
        )
        val first = LocalArchiveRepository.restore(ctx, records)
        check(first == LocalArchiveRepository.ImportResult(4, 0, 1))
        val replay = LocalArchiveRepository.restore(ctx, records)
        check(replay == LocalArchiveRepository.ImportResult(0, 4, 0))
        Store(ctx).use { store ->
            check(!store.hasPending())
            check(store.find("known")?.remoteId == 99L)
            check(store.find("pending-note")?.state == "restored")
            check(store.find("pending-note")?.remoteId == null)
            check(store.find("discarded-note")?.state == "discarded")
            check(store.list().filter { it.state == "restored" }.size == 3)
        }
    }
    private fun restoreRollsBack() {
        android.database.sqlite.SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE notes(id TEXT PRIMARY KEY, body TEXT CHECK(length(body)<12), created INTEGER, state TEXT)")
            val records = listOf(BackupRecord("a", "good", 0, "draft"), BackupRecord("b", "blocked by constraint", 0, "draft"))
            check(runCatching { LocalArchiveRepository.restoreTransaction(db, records) }.isFailure)
            check(android.database.DatabaseUtils.queryNumEntries(db, "notes") == 0L)
        }
    }
    private fun migration(ctx: Context,version: Int) {
        ctx.openOrCreateDatabase("capture.db",Context.MODE_PRIVATE,null).use { db ->
            db.execSQL("CREATE TABLE notes(id TEXT PRIMARY KEY,body TEXT NOT NULL,created INTEGER NOT NULL,state TEXT NOT NULL,remote_id INTEGER)")
            db.execSQL("CREATE INDEX notes_queue ON notes(state,created)")
            db.execSQL("INSERT INTO notes VALUES ('legacy','old text',10,'pending',NULL)")
            if(version>=4) db.execSQL("ALTER TABLE notes ADD COLUMN failure_code INTEGER")
            if(version>=2) {
                val marks = if(version>=3) ",marks TEXT NOT NULL DEFAULT '[]'" else ""
                db.execSQL("CREATE TABLE cloud_cache(id INTEGER PRIMARY KEY,body TEXT NOT NULL,created INTEGER NOT NULL$marks)")
                db.execSQL("INSERT INTO cloud_cache(id,body,created) VALUES (77,'cached',20)")
            }
            if(version>=5) db.execSQL("CREATE TABLE sync_reconciliation(note_id TEXT PRIMARY KEY,remote_id INTEGER NOT NULL UNIQUE,confirmed_at INTEGER NOT NULL)")
            if(version>=6) { db.execSQL("ALTER TABLE notes ADD COLUMN diagnostic TEXT"); db.execSQL("ALTER TABLE notes ADD COLUMN receipt_id INTEGER") }
            if(version>=7) { db.execSQL("ALTER TABLE notes ADD COLUMN receipt_slug TEXT"); db.execSQL("ALTER TABLE notes ADD COLUMN response_shape TEXT") }
            if(version>=8) db.execSQL("CREATE TABLE remote_presence(remote_id INTEGER PRIMARY KEY, checked_at INTEGER NOT NULL, presence TEXT NOT NULL)")
            if (version >= 9) {
                installAccountSchema(db,upgrading = true)
                db.execSQL("UPDATE sync_account SET owner_id=17,credential='sealed',needs_original=0")
                db.execSQL("INSERT INTO sync_pauses VALUES(429)")
                db.execSQL("UPDATE cloud_cache SET pinned=1")
            }
            db.version=version
        }
        Store(ctx).use { store ->
            check(store.find("legacy")?.body=="old text")
            check(store.find("legacy")?.failureCode==null)
            check(store.writableDatabase.version==10)
            check(store.cachedCloud().size==if(version>=2) 1 else 0)
            check(store.syncOverview().confirmedAt == null)
            if (version >= 9) {
                check(store.accountSnapshot().binding.owner == 17L && store.accountSnapshot().cipher == "sealed")
                check(store.pausedCodes() == setOf(429) && store.cachedCloud().single().pinned)
            }
        }
    }
    private fun remoteRemoval(ctx: Context) {
        Store(ctx).use { s ->
            s.add("known","text"); check(s.transition("known","pending","sending")); check(s.transition("known","sending","sent",7))
            s.cacheCloud(listOf(CloudNote(7,"text",10)))
            s.observeRemote(mapOf(7L to RemotePresence.UNKNOWN))
            check(s.find("known")?.state=="sent")
            s.observeRemote(mapOf(7L to RemotePresence.UNAVAILABLE))
            check(s.find("known")?.state=="remote_missing" && s.cachedCloud().isEmpty() && s.list().isEmpty())
            check(s.removedNotes().single().body=="text" && !s.hasPending())
            s.observeRemote(mapOf(7L to RemotePresence.PRESENT))
            check(s.find("known")?.state=="sent")
            s.observeRemote(mapOf(7L to RemotePresence.DELETED))
            check(s.find("known")?.state=="remote_deleted")
            check(s.removeLocal("known","remote_deleted"))
            s.observeRemote(mapOf(7L to RemotePresence.PRESENT))
            check(s.find("known")?.state=="discarded")
            s.add("unknown","same"); check(s.transition("unknown","pending","sending"))
            check(!s.removeLocal("unknown","pending") && !s.removeLocal("unknown","sending"))
            check(s.transition("unknown","sending","uncertain"))
            check(s.removeLocal("unknown","uncertain"))
            check(!s.confirmUncertain("unknown",8) && !s.hasPending() && s.uncertainNotes().isEmpty())
            s.retryBlocked(); check(!s.hasPending())
        }
    }
    private fun slugReceipt(ctx: Context) {
        fun parse(raw: String)=CreateReceipt.parse(200,org.json.JSONObject(raw))
        val url=parse("""{"success":true,"data":{"note_url":"https://www.yuque.com/r/note/abc-def"}}""")
        check(url.receiptSlug=="abc-def" && url.id==null)
        check(url.responseShape?.contains("data.note_url:string")==true)
        check(url.responseShape?.contains("abc-def")==false)
        check(parse("""{"success":true,"data":{"note_url":"https://evil.example/r/note/x"}}""").receiptSlug==null)
        check(parse("""{"success":true,"data":{"slug":"a","note_url":"https://www.yuque.com/r/note/b"}}""").diagnostic==UploadDiagnostic.CONFLICTING_RECEIPT)
        check(parse("""{"success":true,"id":7}""").receiptId==7L)
        check(parse("""{"success":true,"data":{"note_id":"8"}}""").receiptId==8L)
        check(ReceiptLookup.resolve("abc-def",page={ n -> if(n==1) listOf(1L to "other") to true else listOf(7L to "abc-def") to false })==7L)
        check(ReceiptLookup.resolve("abc-def",page={ listOf(7L to "abc-def",8L to "abc-def") to false })==null)
        check(ReceiptLookup.resolve("abc-def",page={ listOf(7L to "other") to false })==null)
        Store(ctx).use { s ->
            s.add("url","test")
            SyncDrain.run(s,{url},{false},20)
            val row=s.find("url")!!
            check(row.receiptSlug=="abc-def" && row.responseShape==url.responseShape && row.state=="uncertain")
        }
    }
    private fun receipt(ctx: Context) {
        fun parse(raw: String) = CreateReceipt.parse(200,org.json.JSONObject(raw))
        check(parse("""{"success":true,"data":{"id":7}}""").id==7L)
        check(parse("""{"success":true,"data":{"id":"7"}}""").id==7L)
        check(parse("""{"data":{"id":7}}""").receiptId==7L)
        check(parse("""{"data":{"success":true,"data":{"id":7}}}""").receiptId==7L)
        check(parse("""{"success":false,"data":{"id":7}}""").receiptId==null)
        check(parse("""{"success":true,"data":{"id":7.5}}""").state==UploadState.UNCERTAIN)
        check(parse("""{"data":{"id":7,"data":{"id":8}}}""").receiptId==null)
        Store(ctx).use { s ->
            s.add("uncertain","text")
            SyncDrain.run(s,{parse("""{"data":{"id":7}}""")},{false},20)
            val row=s.find("uncertain")!!
            check(row.state=="uncertain" && row.remoteId==null && row.receiptId==7L)
            check(row.diagnostic==UploadDiagnostic.MISSING_SUCCESS && row.failureCode==200)
            check(s.confirmUncertain("uncertain",7))
            check(s.find("uncertain")?.diagnostic==null)
        }
    }
    private fun reconcile(ctx: Context) {
        Store(ctx).use { s ->
            for(id in listOf("a","b")) {
                s.add(id,"local text")
                check(s.transition(id,"pending","sending"))
                check(s.transition(id,"sending","uncertain"))
            }
            s.add("pending","other")
            check(!s.confirmUncertain("pending",70))
            check(s.confirmUncertain("a",70))
            check(!s.confirmUncertain("b",70))
            check(!s.confirmUncertain("a",71))
            check(s.find("a")?.body=="local text" && s.find("a")?.remoteId==70L)
            check(s.find("b")?.state=="uncertain")
            check(s.writableDatabase.rawQuery("SELECT count(*) FROM sync_reconciliation",null).use { it.moveToFirst(); it.getInt(0)==1 })
        }
    }
    private fun queue(ctx: Context) {
        Store(ctx).use { s ->
            s.add("a","a"); s.add("b","b")
            var calls=0
            SyncDrain.run(s,{ calls++; SyncPolicy.classify(401) },{false},20)
            check(calls==1 && s.queuePaused() && s.stateCounts()["pending"]==1)
            SyncDrain.run(s,{error("paused queue invoked upload")},{false},20)
            s.retryBlocked()
            check(!s.queuePaused())
            SyncDrain.run(s,{if(it=="a") UploadResult(UploadState.SENT,99) else UploadResult(UploadState.UNCERTAIN)},{false},20)
            check(s.find("a")?.remoteId==99L)
            check(s.find("b")?.state=="uncertain")
            check(!s.hasPending())
            SyncDrain.run(s,{error("ambiguous record replayed")},{false},20)
        }
    }
    private fun historyBudget(ctx: Context) {
        Store(ctx).use { s ->
            s.add("unresolved","old pending")
            for(i in 1..205) {
                val id="sent-$i"
                s.add(id,"saved")
                check(s.transition(id,"pending","sending"))
                check(s.transition(id,"sending","sent",i.toLong()))
            }
            val rows=s.list()
            check(rows.size==201 && rows.any { it.id=="unresolved" })
            check(rows.map { it.id }.distinct().size==rows.size)
        }
    }
    private fun cache(ctx: Context) {
        Store(ctx).use { s ->
            val notes=(1L..45L).map { CloudNote(it,"text",it) }
            s.cacheCloud(notes,true)
            s.cacheCloud(listOf(CloudNote(45,"updated",45,listOf(NoteMark(0,7,"bold")))),false)
            check(s.cachedCloud().size==45)
            check(s.cachedCloud().first().body=="updated")
            check(s.cachedCloud().first().marks.single().kind=="bold")
            s.cacheCloud((46L..250L).map { CloudNote(it,"more",it) },false)
            check(s.cachedCloud().size==200)
            s.cacheCloud(listOf(CloudNote(250,"last",250)),true)
            check(s.cachedCloud().single().id==250L)
        }
    }
    private fun draft(ctx: Context) {
        val p=ctx.getSharedPreferences("draft",Context.MODE_PRIVATE)
        p.edit().putString("id","original").putString("body","saved")
            .putString("queued_share","next").putBoolean("save_started",true).commit()
        Store(ctx).use { it.add("original","saved") }
        val restored=DraftJournal.recover(ctx)
        check(restored.id!="original" && restored.body=="next" && !restored.saving)
        check(DraftJournal.begin(ctx,restored.id,"next"))
        DraftJournal.share(ctx,"third",true)
        val after=DraftJournal.persist(ctx,restored.id,"next")
        check(after.body=="third" && after.id!=restored.id)
        Store(ctx).use { check(it.find(restored.id)?.body=="next"); check(it.stateCounts()["pending"]==2) }
    }
    private fun offline(ctx: Context) {
        Store(ctx).use { s ->
            s.add("interrupted","test")
            check(s.transition("interrupted","pending","sending"))
        }
        SyncWorker.schedule(ctx)
        Store(ctx).use { s -> check(s.find("interrupted")?.state=="uncertain"); check(!s.hasPending()) }
    }
}
