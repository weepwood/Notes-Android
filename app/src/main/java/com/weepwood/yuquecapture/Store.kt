package com.weepwood.yuquecapture

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class DraftAlreadySavedException : IllegalStateException("Draft already saved with different text")

class Store(context: Context) : SQLiteOpenHelper(context, "capture.db", null, 8), SyncQueue {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE notes(id TEXT PRIMARY KEY, body TEXT NOT NULL, created INTEGER NOT NULL, state TEXT NOT NULL, remote_id INTEGER, failure_code INTEGER, diagnostic TEXT, receipt_id INTEGER, receipt_slug TEXT, response_shape TEXT)")
        db.execSQL("CREATE INDEX notes_queue ON notes(state,created)")
        createCloudCache(db)
        createReconciliationLog(db)
        createPresenceTable(db)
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
        require(new == 8 && old in 1..7)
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
        createPresenceTable(db)
    }
    fun cachedCloud(): List<CloudNote> = readableDatabase.query("cloud_cache",arrayOf("id","body","created","marks"),null,null,null,null,"created DESC","200").use { c ->
        buildList { while(c.moveToNext()) add(CloudNote(c.getLong(0),c.getString(1),c.getLong(2),decodeMarks(c.getString(3)))) }
    }
    fun cacheCloud(notes: List<CloudNote>, complete: Boolean = false) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (complete) db.delete("cloud_cache",null,null)
            notes.sortedByDescending { it.created }.take(200).forEach {
                db.insertWithOnConflict("cloud_cache",null,ContentValues().apply {
                    put("id",it.id); put("body",it.body); put("created",it.created); put("marks",encodeMarks(it.marks))
                },SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
            }
            db.execSQL("DELETE FROM cloud_cache WHERE id NOT IN (SELECT id FROM cloud_cache ORDER BY created DESC,id DESC LIMIT 200)")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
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
    fun list(limit: Int = 200): List<LocalNote> =
        query("state IN ('pending','sending','blocked','uncertain') OR id IN (SELECT id FROM notes WHERE state='sent' ORDER BY created DESC,id DESC LIMIT ?)",
            arrayOf(limit.toString()),"created DESC,id DESC",null)
    fun removedNotes(): List<LocalNote> = query("state IN ('remote_missing','remote_deleted','discarded')",null,"created DESC,id DESC",null)
    fun removeLocal(id: String, expectedState: String): Boolean {
        if(!canRemoveLocal(expectedState)) return false
        // Tombstone preserves the UUID and original body. No POST, no DELETE, no retry.
        val changed=writableDatabase.update("notes",ContentValues().apply { put("state","discarded") },
            "id=? AND state=?",arrayOf(id,expectedState))==1
        if(changed) noteChanges.publish()
        return changed
    }
    fun remoteCheckCandidates(excluded: Set<Long>,limit: Int=6): List<Long> {
        return readableDatabase.rawQuery(
            "SELECT ids.remote_id FROM (SELECT remote_id,MIN(priority) AS priority FROM (SELECT remote_id,0 AS priority FROM notes WHERE state IN ('sent','remote_missing','remote_deleted') AND remote_id IS NOT NULL UNION ALL SELECT id AS remote_id,1 AS priority FROM cloud_cache) GROUP BY remote_id) ids LEFT JOIN remote_presence p ON p.remote_id=ids.remote_id ORDER BY COALESCE(p.checked_at,0),ids.priority,ids.remote_id DESC",null
        ).use { c -> buildList { while(size<limit && c.moveToNext()) { val id=c.getLong(0); if(id !in excluded) add(id) } } }
    }
    internal fun observeRemote(observations: Map<Long,RemotePresence>) {
        if(observations.isEmpty()) return
        val db=writableDatabase
        var changed=false
        db.beginTransaction()
        try {
            for((id,presence) in observations) {
                if(id<=0) continue
                db.insertWithOnConflict("remote_presence",null,ContentValues().apply {
                    put("remote_id",id); put("checked_at",System.currentTimeMillis()); put("presence",presence.name)
                },SQLiteDatabase.CONFLICT_REPLACE)
                if(presence==RemotePresence.UNKNOWN) continue
                val fromStates=listOf("sent","remote_missing","remote_deleted")
                for(from in fromStates) {
                    val next=stateAfterObservation(from,presence)
                    if(next!=from && db.update("notes",ContentValues().apply { put("state",next) },
                        "remote_id=? AND state=?",arrayOf(id.toString(),from))>0) changed=true
                }
                if(presence in setOf(RemotePresence.DELETED,RemotePresence.UNAVAILABLE))
                    if(db.delete("cloud_cache","id=?",arrayOf(id.toString()))>0) changed=true
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        if(changed) noteChanges.publish()
    }
    fun uncertainNotes(): List<LocalNote> = query("state='uncertain'",null,"created DESC,id DESC",null)
    fun find(id: String): LocalNote? = query("id=?",arrayOf(id),"created DESC","1").firstOrNull()
    override fun queuePaused(): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM notes WHERE state='blocked' AND failure_code IN (401,403,404,429) LIMIT 1",null
    ).use { it.moveToFirst() }
    override fun hasPending(): Boolean = readableDatabase.rawQuery("SELECT 1 FROM notes WHERE state='pending' LIMIT 1",null).use { it.moveToFirst() }
    private fun query(where: String?, args: Array<String>?, order: String, limit: String?): List<LocalNote> =
        readableDatabase.query("notes",arrayOf("id","body","state","remote_id","created","failure_code","diagnostic","receipt_id","receipt_slug","response_shape"),where,args,null,null,order,limit).use { c ->
            buildList { while(c.moveToNext()) add(LocalNote(c.getString(0),c.getString(1),c.getString(2),if(c.isNull(3)) null else c.getLong(3),c.getLong(4),if(c.isNull(5)) null else c.getInt(5),
                c.getString(6)?.let { runCatching { UploadDiagnostic.valueOf(it) }.getOrNull() },
                if(c.isNull(7)) null else c.getLong(7),c.getString(8),c.getString(9))) }
        }
    fun recoverInterrupted() {
        val count = writableDatabase.update("notes",ContentValues().apply { put("state","uncertain"); put("diagnostic",UploadDiagnostic.INTERRUPTED.name) },"state=?",arrayOf("sending"))
        if (count > 0) noteChanges.publish()
    }
    override fun next(): LocalNote? = query("state=?",arrayOf("pending"),"created ASC,id ASC","1").firstOrNull()
    override fun transition(id: String, from: String, to: String, remote: Long?, failureCode: Int?, diagnostic: UploadDiagnostic?, receiptId: Long?, receiptSlug: String?, responseShape: String?): Boolean {
        require(to != "sent" || (remote != null && remote > 0))
        val changed = writableDatabase.update("notes",ContentValues().apply {
            put("state",to); if(remote != null) put("remote_id",remote)
            if(failureCode != null) put("failure_code",failureCode) else putNull("failure_code")
            if(diagnostic != null) put("diagnostic",diagnostic.name) else putNull("diagnostic")
            if(receiptId != null) put("receipt_id",receiptId) else putNull("receipt_id")
            if(receiptSlug != null) put("receipt_slug",receiptSlug) else putNull("receipt_slug")
            if(responseShape != null) put("response_shape",responseShape) else putNull("response_shape")
        },"id=? AND state=?",arrayOf(id,from)) == 1
        if (changed) noteChanges.publish()
        return changed
    }
    /** Explicit local reconciliation only. Never sends or deletes a cloud note. */
    fun confirmUncertain(id: String, remote: Long): Boolean {
        require(remote > 0)
        val db = writableDatabase
        var changed = false
        db.beginTransaction()
        try {
            val occupied = db.rawQuery("SELECT 1 FROM notes WHERE remote_id=? LIMIT 1",arrayOf(remote.toString())).use { it.moveToFirst() }
            if(!occupied) {
                changed = db.update("notes",ContentValues().apply {
                    put("state","sent"); put("remote_id",remote); putNull("failure_code"); putNull("diagnostic"); putNull("receipt_id"); putNull("receipt_slug")
                },"id=? AND state='uncertain' AND remote_id IS NULL",arrayOf(id)) == 1
                if(changed) db.insertOrThrow("sync_reconciliation",null,ContentValues().apply {
                    put("note_id",id); put("remote_id",remote); put("confirmed_at",System.currentTimeMillis())
                })
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        if(changed) noteChanges.publish()
        return changed
    }
    fun retryBlocked() {
        val count = writableDatabase.update("notes",ContentValues().apply { put("state","pending"); putNull("failure_code"); putNull("diagnostic"); putNull("receipt_id"); putNull("receipt_slug"); putNull("response_shape") },"state=?",arrayOf("blocked"))
        if (count > 0) noteChanges.publish()
    }
}
