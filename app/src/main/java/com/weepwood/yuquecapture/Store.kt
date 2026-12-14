package com.weepwood.yuquecapture

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class DraftAlreadySavedException : IllegalStateException("Draft already saved with different text")

class Store(context: Context) : SQLiteOpenHelper(context, "capture.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE notes(id TEXT PRIMARY KEY, body TEXT NOT NULL, created INTEGER NOT NULL, state TEXT NOT NULL, remote_id INTEGER)")
        db.execSQL("CREATE INDEX notes_queue ON notes(state,created)")
        createCloudCache(db)
    }
    private fun createCloudCache(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE cloud_cache(id INTEGER PRIMARY KEY, body TEXT NOT NULL, created INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old == 1 && new == 2) createCloudCache(db) else error("Migration required")
    }
    fun cachedCloud(): List<CloudNote> = readableDatabase.query("cloud_cache",arrayOf("id","body","created"),null,null,null,null,"created DESC","200").use { c ->
        buildList { while(c.moveToNext()) add(CloudNote(c.getLong(0),c.getString(1),c.getLong(2))) }
    }
    fun cacheCloud(notes: List<CloudNote>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("cloud_cache",null,null)
            notes.sortedByDescending { it.created }.take(200).forEach {
                db.insertOrThrow("cloud_cache",null,ContentValues().apply {
                    put("id",it.id); put("body",it.body); put("created",it.created)
                })
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun add(id: String, body: String) {
        require(body.isNotBlank())
        val inserted = writableDatabase.insertWithOnConflict("notes",null,ContentValues().apply {
            put("id",id); put("body",body); put("created",System.currentTimeMillis()); put("state","pending")
        },SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted == -1L) {
            val existing = query("id=?",arrayOf(id),"created DESC","1").firstOrNull()
            checkNotNull(existing) { "Local insert failed" }
            if (existing.body != body) throw DraftAlreadySavedException()
        }
    }
    fun list(limit: Int = 200): List<LocalNote> = query(null, null, "created DESC", limit.toString())
    private fun query(where: String?, args: Array<String>?, order: String, limit: String): List<LocalNote> =
        readableDatabase.query("notes",arrayOf("id","body","state","remote_id","created"),where,args,null,null,order,limit).use { c ->
            buildList { while(c.moveToNext()) add(LocalNote(c.getString(0),c.getString(1),c.getString(2),if(c.isNull(3)) null else c.getLong(3),c.getLong(4))) }
        }
    fun recoverInterrupted() { writableDatabase.execSQL("UPDATE notes SET state='uncertain' WHERE state='sending'") }
    fun next(): LocalNote? = query("state=?",arrayOf("pending"),"created ASC","1").firstOrNull()
    fun transition(id: String, from: String, to: String, remote: Long? = null): Boolean =
        writableDatabase.update("notes",ContentValues().apply { put("state",to); if(remote != null) put("remote_id",remote) },"id=? AND state=?",arrayOf(id,from)) == 1
    fun retryBlocked() { writableDatabase.execSQL("UPDATE notes SET state='pending' WHERE state='blocked'") }
}
