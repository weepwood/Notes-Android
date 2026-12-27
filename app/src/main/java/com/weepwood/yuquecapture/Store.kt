package com.weepwood.yuquecapture

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class DraftAlreadySavedException : IllegalStateException("Draft already saved with different text")

/** SQL fragments are private schema names, never user-supplied data. Leave room in the
 * CursorWindow for metadata and a second text column, then fetch larger values by ID. */
internal fun windowText(field: String) =
    "CASE WHEN length(CAST($field AS BLOB)) <= 786432 THEN $field END AS $field"

internal fun SQLiteDatabase.fullText(table: String, field: String, id: String): String =
    compileStatement("SELECT $field FROM $table WHERE id=?").use {
        it.bindString(1,id)
        it.simpleQueryForString()
    }

class Store(context: Context) : SQLiteOpenHelper(context, "capture.db", null, 10), SyncQueue {
    private companion object {
        const val REMOVED = "state IN ('remote_missing','remote_deleted','discarded')"
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE notes(id TEXT PRIMARY KEY, body TEXT NOT NULL, created INTEGER NOT NULL, state TEXT NOT NULL, remote_id INTEGER, failure_code INTEGER, diagnostic TEXT, receipt_id INTEGER, receipt_slug TEXT, response_shape TEXT)")
        createCloudCache(db)
        createReconciliationLog(db)
        createPresenceTable(db)
        installAccountSchema(db,upgrading=false)
        installHistorySchema(db)
    }
    private fun installHistorySchema(db: SQLiteDatabase) {
        // Include the UUID tie-breaker. Pages of same-time notes can seek from their tail.
        db.execSQL("CREATE INDEX notes_queue ON notes(state,created,id)")
        db.execSQL("CREATE INDEX notes_removed ON notes(created,id) WHERE $REMOVED")
        // Capture time, a manual reconciliation and cache freshness are not upload receipts.
        db.execSQL("CREATE TABLE upload_progress(singleton INTEGER PRIMARY KEY CHECK(singleton=1), confirmed_at INTEGER NOT NULL)")
    }
    private fun createPresenceTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE remote_presence(remote_id INTEGER PRIMARY KEY, checked_at INTEGER NOT NULL, presence TEXT NOT NULL)")
    }
    private fun createReconciliationLog(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE sync_reconciliation(note_id TEXT PRIMARY KEY, remote_id INTEGER NOT NULL UNIQUE, confirmed_at INTEGER NOT NULL)")
    }
    private fun createCloudCache(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE cloud_cache(id INTEGER PRIMARY KEY, body TEXT NOT NULL, created INTEGER NOT NULL, marks TEXT NOT NULL DEFAULT '[]')")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        require(new == 10 && old in 1..9)
        if (old == 1) createCloudCache(db)
        if (old == 2) db.execSQL("ALTER TABLE cloud_cache ADD COLUMN marks TEXT NOT NULL DEFAULT '[]'")
        if(old < 4) db.execSQL("ALTER TABLE notes ADD COLUMN failure_code INTEGER")
        if(old < 5) createReconciliationLog(db)
        if(old < 6) {
            db.execSQL("ALTER TABLE notes ADD COLUMN diagnostic TEXT")
            db.execSQL("ALTER TABLE notes ADD COLUMN receipt_id INTEGER")
        }
        if(old < 7) {
            db.execSQL("ALTER TABLE notes ADD COLUMN receipt_slug TEXT")
            db.execSQL("ALTER TABLE notes ADD COLUMN response_shape TEXT")
        }
        if(old < 8) createPresenceTable(db)
        if (old < 9) installAccountSchema(db,upgrading=true)
        db.execSQL("DROP INDEX IF EXISTS notes_queue")
        installHistorySchema(db)
    }

    fun cachedCloud(): List<CloudNote> = cachedCloud(null)
    internal fun cachedCloud(only: Long?): List<CloudNote> = readableDatabase.query(
        "cloud_cache",arrayOf("id",windowText("body"),"created",windowText("marks"),"pinned"),
        only?.let { "id=?" },only?.let { arrayOf(it.toString()) },null,null,"created DESC,id DESC","200"
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val body = c.getString(1) ?: readableDatabase.fullText("cloud_cache","body",id.toString())
                val marks = c.getString(3) ?: readableDatabase.fullText("cloud_cache","marks",id.toString())
                add(CloudNote(id,body,c.getLong(2),decodeMarks(marks),c.getInt(4) != 0))
            }
        }
    }
    fun cacheCloud(notes: List<CloudNote>, complete: Boolean = false) =
        transaction { writeCloud(it,notes,complete,resetPins = false); trimCache(it) }

    /** A single commit exposes the new page, pin state and presence decisions together. */
    internal fun applyCloudPage(notes: List<CloudNote>, deleted: Set<Long>, first: Boolean, more: Boolean) {
        val observations = notes.associate { it.id to RemotePresence.PRESENT } +
            deleted.associateWith { RemotePresence.DELETED }
        val changed = transaction { db ->
            writeCloud(db,notes,complete = first && !more,resetPins = first)
            val updated = recordPresence(db,observations)
            // Trim after deletions so a newly freed slot is usable by this very page.
            trimCache(db)
            updated
        }
        if (changed) noteChanges.publish()
    }

    private fun writeCloud(db: SQLiteDatabase, notes: List<CloudNote>, complete: Boolean, resetPins: Boolean) {
        if (complete) db.delete("cloud_cache",null,null)
        else if (resetPins) db.execSQL("UPDATE cloud_cache SET pinned=0 WHERE pinned<>0")
        val order = compareByDescending<CloudNote> { it.created }.thenByDescending { it.id }
        val newest = if (notes.size > 200) notes.sortedWith(order).take(200) else notes
        for (note in newest) {
            db.insertWithOnConflict("cloud_cache",null,ContentValues().apply {
                put("id",note.id)
                put("body",note.body)
                put("created",note.created)
                put("marks",encodeMarks(note.marks))
                put("pinned",if (note.pinned) 1 else 0)
            },SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
        }
    }

    private fun trimCache(db: SQLiteDatabase) {
        db.execSQL("DELETE FROM cloud_cache WHERE id NOT IN (SELECT id FROM cloud_cache ORDER BY created DESC,id DESC LIMIT 200)")
    }

    private fun encodeMarks(marks: List<NoteMark>): String = org.json.JSONArray().apply {
        marks.forEach { m -> put(org.json.JSONArray().put(m.start).put(m.end).put(m.kind).put(m.target)) }
    }.toString()
    private fun decodeMarks(raw: String): List<NoteMark> = runCatching {
        val arr = org.json.JSONArray(raw)
        buildList { for (i in 0 until arr.length()) {
            val m = arr.getJSONArray(i)
            add(NoteMark(m.getInt(0),m.getInt(1),m.getString(2),m.optString(3)))
        } }
    }.getOrDefault(emptyList())
    fun add(id: String, body: String) {
        require(body.isNotBlank())
        val inserted = writableDatabase.insertWithOnConflict("notes",null,ContentValues().apply {
            put("id",id); put("body",body); put("created",System.currentTimeMillis()); put("state","pending")
        },SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted == -1L) {
            val existing = query("id=?",arrayOf(id),"created DESC","1").firstOrNull()
            checkNotNull(existing) { "Local insert failed" }
            if (existing.body != body) throw DraftAlreadySavedException()
        } else noteChanges.publish()
    }
    fun stateCounts(): Map<String,Int> = readableDatabase.rawQuery("SELECT state, COUNT(*) FROM notes GROUP BY state",null).use { c ->
        buildMap { while(c.moveToNext()) put(c.getString(0),c.getInt(1)) }
    }
    // Keep unresolved records visible even when the recent synced history exceeds its display budget.
    fun list(limit: Int = 200): List<LocalNote> = historyRows(limit,false)

    /** UI projection only. Saving, sync, exports, comparisons and detail views read full rows. */
    internal fun timelineRows(): List<LocalNote> = historyRows(200,true)

    private fun historyRows(limit: Int, preview: Boolean): List<LocalNote> =
        query("state IN ('pending','sending','blocked','uncertain','restored') OR id IN (SELECT id FROM notes WHERE state='sent' ORDER BY created DESC,id DESC LIMIT ?)",
            arrayOf(limit.toString()),"created DESC,id DESC",null,preview)
    internal fun sentCreationTimes(ids: Collection<Long>): Map<Long,Long> = buildMap {
        ids.filter { it > 0 }.distinct().chunked(400).forEach { batch ->
            val placeholders = batch.joinToString(",") { "?" }
            readableDatabase.rawQuery(
                "SELECT remote_id,MIN(created) FROM notes WHERE state='sent' AND created>0 AND remote_id IN ($placeholders) GROUP BY remote_id",
                batch.map { it.toString() }.toTypedArray()
            ).use { c -> while (c.moveToNext()) put(c.getLong(0),c.getLong(1)) }
        }
    }
    internal data class ReviewKey(val created: Long, val id: String)
    internal data class ReviewPage(val rows: List<LocalNote>, val next: ReviewKey?)

    /** Strictly older than the previous tail; newer inserts cannot shift an OFFSET. */
    internal fun reviewPage(removed: Boolean, after: ReviewKey? = null, limit: Int = 30,
                            preview: Boolean = false): ReviewPage {
        require(limit in 1..50)
        val states = if (removed) REMOVED else "state='uncertain'"
        val where = if (after == null) states else "$states AND (created,id)<(?,?)"
        val args = after?.let { arrayOf(it.created.toString(), it.id) }
        val result = query(where,args,"created DESC,id DESC",(limit + 1).toString(),
            preview = preview,removedIndex = removed)
        val rows = result.take(limit)
        val next = if (result.size > limit) rows.last().let { ReviewKey(it.created,it.id) } else null
        return ReviewPage(rows, next)
    }

    fun removedNotes(): List<LocalNote> = query(REMOVED,null,"created DESC,id DESC",null,removedIndex = true)
    fun removeLocal(id: String, expectedState: String): Boolean {
        if(!canRemoveLocal(expectedState)) return false
        // Tombstone preserves the UUID and original body. No POST, no DELETE, no retry.
        val changed=writableDatabase.update("notes",ContentValues().apply { put("state","discarded") },
            "id=? AND state=?",arrayOf(id,expectedState))==1
        if(changed) noteChanges.publish()
        return changed
    }
    /** Undo hiding without guessing the old upload outcome. Never clear a receipt or resume a queue. */
    internal fun restoreLocal(id: String): Boolean {
        val changed = writableDatabase.update("notes",ContentValues().apply { put("state","restored") },
            "id=? AND state='discarded'",arrayOf(id)) == 1
        if (changed) noteChanges.publish()
        return changed
    }
    fun remoteCheckCandidates(excluded: Set<Long>,limit: Int=6): List<Long> {
        return readableDatabase.rawQuery(
            "SELECT ids.remote_id FROM (SELECT remote_id,MIN(priority) AS priority FROM (SELECT remote_id,0 AS priority FROM notes WHERE state IN ('sent','remote_missing','remote_deleted') AND remote_id IS NOT NULL UNION ALL SELECT id AS remote_id,1 AS priority FROM cloud_cache) GROUP BY remote_id) ids LEFT JOIN remote_presence p ON p.remote_id=ids.remote_id ORDER BY COALESCE(p.checked_at,0),ids.priority,ids.remote_id DESC",null
        ).use { c -> buildList { while(size<limit && c.moveToNext()) { val id=c.getLong(0); if(id !in excluded) add(id) } } }
    }
    internal fun observeRemote(observations: Map<Long,RemotePresence>) {
        if (observations.isNotEmpty() && transaction { recordPresence(it,observations) }) noteChanges.publish()
    }

    private fun recordPresence(db: SQLiteDatabase, observations: Map<Long,RemotePresence>): Boolean {
        var changed = false
        val fromStates = listOf("sent","remote_missing","remote_deleted")
        val now = System.currentTimeMillis()
        for ((id,presence) in observations) {
            if (id <= 0) continue
            db.insertWithOnConflict("remote_presence",null,ContentValues().apply {
                put("remote_id",id)
                put("checked_at",now)
                put("presence",presence.name)
            },SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
            if (presence == RemotePresence.UNKNOWN) continue
            for (from in fromStates) {
                val next = stateAfterObservation(from,presence)
                if (next == from) continue
                if (db.update("notes",ContentValues().apply { put("state",next) },
                        "remote_id=? AND state=?",arrayOf(id.toString(),from)) > 0) changed = true
            }
            if (presence == RemotePresence.DELETED || presence == RemotePresence.UNAVAILABLE) {
                if (db.delete("cloud_cache","id=?",arrayOf(id.toString())) > 0) changed = true
            }
        }
        return changed
    }

    fun uncertainNotes(): List<LocalNote> = query("state='uncertain'",null,"created DESC,id DESC",null)
    fun find(id: String): LocalNote? = query("id=?",arrayOf(id),"created DESC","1").firstOrNull()
    internal fun reviewPreview(id: String): LocalNote? =
        query("id=?",arrayOf(id),"created DESC","1",preview = true).firstOrNull()
    override fun queuePaused(): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM sync_pauses LIMIT 1",null
    ).use { it.moveToFirst() }
    internal fun pausedCodes(): Set<Int> = readableDatabase.rawQuery("SELECT code FROM sync_pauses",null).use { c ->
        buildSet { while(c.moveToNext()) add(c.getInt(0)) }
    }
    override fun hasPending(): Boolean = readableDatabase.rawQuery("SELECT 1 FROM notes WHERE state='pending' LIMIT 1",null).use { it.moveToFirst() }
    private fun query(where: String?, args: Array<String>?, order: String, limit: String?,
                      preview: Boolean = false, removedIndex: Boolean = false): List<LocalNote> {
        // One extra code point tells FeedRow.preview when to render an ellipsis.
        val body = if (preview) "substr(body,1,${CARD_CHARS+1}) AS body" else windowText("body")
        // A state-leading index cannot produce one chronological stream across three states.
        val source = if (removedIndex) "notes INDEXED BY notes_removed" else "notes"
        return readableDatabase.query(source,arrayOf("id",body,"state","remote_id","created","failure_code","diagnostic","receipt_id","receipt_slug","response_shape"),where,args,null,null,order,limit).use { c ->
            buildList { while(c.moveToNext()) add(LocalNote(c.getString(0),c.getString(1) ?: readableDatabase.fullText("notes","body",c.getString(0)),c.getString(2),if(c.isNull(3)) null else c.getLong(3),c.getLong(4),if(c.isNull(5)) null else c.getInt(5),
                c.getString(6)?.let { runCatching { UploadDiagnostic.valueOf(it) }.getOrNull() },
                if(c.isNull(7)) null else c.getLong(7),c.getString(8),c.getString(9))) }
        }
    }
    fun recoverInterrupted() {
        val count = writableDatabase.update("notes",ContentValues().apply { put("state","uncertain"); put("diagnostic",UploadDiagnostic.INTERRUPTED.name) },"state=?",arrayOf("sending"))
        if (count > 0) noteChanges.publish()
    }
    override fun next(): LocalNote? = query("state=?",arrayOf("pending"),"created ASC,id ASC","1").firstOrNull()
    /** One transaction for the automatic receipt, including the conflict fallback. */
    override fun finishUpload(id: String, result: UploadResult): UploadState {
        val state = transaction { db ->
            val recorded = super<SyncQueue>.finishUpload(id,result)
            if (recorded == UploadState.SENT) {
                db.execSQL("INSERT OR REPLACE INTO upload_progress(singleton,confirmed_at) VALUES(1,?)",
                    arrayOf(System.currentTimeMillis()))
            }
            recorded
        }
        noteChanges.publish()
        return state
    }

    private fun <T> transaction(action: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val result = action(db)
            db.setTransactionSuccessful()
            return result
        } finally { db.endTransaction() }
    }

    /** Manual confirmation and a POST receipt must compete for the same unique identity. */
    private fun claimRemote(db: SQLiteDatabase, id: String, from: String, remote: Long, values: ContentValues): Boolean {
        require(remote > 0 && from in setOf("sending","uncertain"))
        val key = remote.toString()
        val occupied = db.rawQuery(
            "SELECT 1 FROM notes WHERE remote_id=? UNION ALL SELECT 1 FROM sync_reconciliation WHERE remote_id=? LIMIT 1",
            arrayOf(key,key)
        ).use { it.moveToFirst() }
        if (occupied) return false
        values.put("state","sent")
        values.put("remote_id",remote)
        return db.update("notes",values,"id=? AND state=? AND remote_id IS NULL",arrayOf(id,from)) == 1
    }

    override fun transition(id: String, from: String, to: String, remote: Long?, failureCode: Int?,
                            diagnostic: UploadDiagnostic?, receiptId: Long?, receiptSlug: String?, responseShape: String?): Boolean {
        require((to == "sent") == (remote != null))
        val values = ContentValues().apply {
            put("state",to)
            if(failureCode != null) put("failure_code",failureCode) else putNull("failure_code")
            if(diagnostic != null) put("diagnostic",diagnostic.name) else putNull("diagnostic")
            if(receiptId != null) put("receipt_id",receiptId) else putNull("receipt_id")
            if(receiptSlug != null) put("receipt_slug",receiptSlug) else putNull("receipt_slug")
            if(responseShape != null) put("response_shape",responseShape) else putNull("response_shape")
        }
        fun record(db: SQLiteDatabase): Boolean {
            if (remote != null) return claimRemote(db,id,from,remote,values)
            val changed = db.update("notes",values,"id=? AND state=?",arrayOf(id,from)) == 1
            if (changed && to == "blocked" && pausesQueue(failureCode)) {
                db.execSQL("INSERT OR IGNORE INTO sync_pauses(code) VALUES(?)", arrayOf(checkNotNull(failureCode)))
            }
            return changed
        }
        // finishUpload owns the surrounding transaction and its post-commit notification.
        val db = writableDatabase
        if (db.inTransaction()) return record(db)
        val changed = transaction(::record)
        if (changed) noteChanges.publish()
        return changed
    }

    /** Explicit local reconciliation only. Never sends or deletes a cloud note. */
    fun confirmUncertain(id: String, remote: Long): Boolean {
        val changed = transaction { db ->
            val values = ContentValues().apply {
                putNull("failure_code"); putNull("diagnostic"); putNull("receipt_id"); putNull("receipt_slug")
            }
            if (!claimRemote(db,id,"uncertain",remote,values)) return@transaction false
            db.insertOrThrow("sync_reconciliation",null,ContentValues().apply {
                put("note_id",id); put("remote_id",remote); put("confirmed_at",System.currentTimeMillis())
            })
            true
        }
        if(changed) noteChanges.publish()
        return changed
    }

    private fun retryValues() = ContentValues().apply {
        put("state","pending"); putNull("failure_code"); putNull("diagnostic")
        putNull("receipt_id"); putNull("receipt_slug"); putNull("response_shape")
    }

    private fun refusalCodes(db: SQLiteDatabase): Map<String,Int> = db.rawQuery(
        "SELECT id,failure_code FROM notes WHERE state='blocked' AND failure_code IS NOT NULL",null
    ).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0),c.getInt(1)) } }

    /** Pauses survive removal of a rejected note, so an empty batch can still resume a queue. */
    internal fun syncOverview(): SyncOverview = transaction { db ->
        val legacy = db.compileStatement(
            "SELECT COUNT(*) FROM notes WHERE state='blocked' AND failure_code IS NULL"
        ).use { it.simpleQueryForLong().toInt() }
        val confirmedAt = db.rawQuery("SELECT confirmed_at FROM upload_progress WHERE singleton=1",null)
            .use { if (it.moveToFirst()) it.getLong(0) else null }
        SyncOverview(stateCounts(),accountSnapshot().binding,refusalCodes(db),pausedCodes(),legacy,confirmedAt)
    }

    internal fun retryBlocked(reason: RetryClass = RetryClass.AUTH, expected: RetryBatch? = null): Int {
        val codes = reason.codes.joinToString(",")
        val (count,resumed) = transaction { db ->
            if (expected != null && expected != RetryBatch.forReason(reason,refusalCodes(db),pausedCodes()))
                throw QueueChanged()
            val count = db.update("notes",retryValues(),"state='blocked' AND failure_code IN ($codes)",null)
            val resumed = db.delete("sync_pauses","code IN ($codes)",null)
            count to resumed
        }
        if (count > 0 || resumed > 0) noteChanges.publish()
        return count
    }

    /** Pre-v4 refusals have no HTTP status. Never include them in a batch retry. */
    internal fun legacyRefusal(after: ReviewKey? = null): LocalNote? {
        val where = "state='blocked' AND failure_code IS NULL" +
            if (after == null) "" else " AND (created>? OR (created=? AND id>?))"
        val args = after?.let { arrayOf(it.created.toString(),it.created.toString(),it.id) }
        return query(where,args,"created ASC,id ASC","1").firstOrNull()
    }

    internal fun retryLegacyRefusal(id: String): Boolean {
        val changed = writableDatabase.update("notes",retryValues(),
            "id=? AND state='blocked' AND failure_code IS NULL",arrayOf(id)) == 1
        if (changed) noteChanges.publish()
        return changed
    }
}
