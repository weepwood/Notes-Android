package com.weepwood.yuquecapture

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

/**
 * One process-local writer for the durable draft. A saved note retains its UUID even if
 * the process dies between inserting it into SQLite and clearing the draft.
 */
internal object DraftJournal {
    private var active: String? = null
    @Volatile private var revision = 0L
    private fun prefs(context: Context) = context.getSharedPreferences("draft",Context.MODE_PRIVATE)
    // Request the existing file before inflating the standalone editor. No value is
    // consulted until activation, so a concurrent share can still change the draft.
    fun prepare(context: Context) { prefs(context) }
    private fun freshId() = UUID.randomUUID().toString()
    @Synchronized fun read(context: Context): DraftState {
        val p = prefs(context)
        val id = p.getString("id",null) ?: freshId().also {
            revision++
            p.edit().putString("id",it).apply()
        }
        return state(p, id)
    }
    private fun state(p: SharedPreferences, id: String) = DraftState(id, p.getString("body","").orEmpty(),
        p.getString("queued_share","").orEmpty(), p.getBoolean("save_started",false))

    // Read-only, even on a new install. All real writers hold this monitor.
    @Synchronized fun archiveDraft(context: Context): ArchiveDraft {
        val p = prefs(context)
        return ArchiveDraft(revision, state(p, p.getString("id", null).orEmpty()))
    }
    // Never acquire the journal monitor while the archive owns a SQLite transaction:
    // recover() reads in the opposite order, and the editor also uses this monitor.
    fun unchanged(version: Long): Boolean = revision == version

    private fun write(context: Context,state: DraftState,durable: Boolean = false) {
        revision++
        val edit = prefs(context).edit().putString("id",state.id).putString("body",state.body)
            .putBoolean("save_started",state.saving)
        if(state.queued.isEmpty()) edit.remove("queued_share") else edit.putString("queued_share",state.queued)
        if(durable) check(edit.commit()) { "Draft journal write failed" } else edit.apply()
    }
    @Synchronized fun update(context: Context,id: String,body: String,expected: String? = null): Boolean {
        val current = read(context)
        if (current.id != id || active != null || current.saving) return false
        if (expected != null && current.body != expected) return false
        write(context,current.copy(body=body))
        return true
    }
    @Synchronized fun share(context: Context,text: String,defer: Boolean): DraftState {
        val next = read(context).withShare(text,defer || active != null)
        write(context,next)
        return next
    }
    @Synchronized fun begin(context: Context,id: String,body: String): Boolean {
        val current = read(context)
        if (active != null || current.saving || current.id != id || body.isBlank() ||
            current.body != body || current.queued.isNotBlank()) return false
        write(context,current.copy(saving=true))
        active = id
        return true
    }
    // Called only on the shared IO executor; never run a database transaction on the UI thread.
    fun persist(context: Context,id: String,body: String): DraftState {
        try {
            synchronized(this) {
                val state = read(context)
                check(active == id && state.id == id && state.body == body)
                write(context,state,true)
            }
            Store(context).use { it.add(id,body) }
            return synchronized(this) {
                val state = read(context)
                check(state.id == id && state.body == body)
                val next = state.recover(body,freshId())
                write(context,next,true)
                next
            }
        } finally {
            synchronized(this) { if(active == id) active = null }
        }
    }
    // Reconcile the journal against the authoritative SQLite row. No POST is performed.
    fun recover(context: Context): DraftState {
        val initial = read(context)
        if (initial.body.isEmpty() && initial.queued.isEmpty() && !initial.saving) return initial
        // Let incoming text enter the journal while SQLite opens or upgrades its schema.
        val saved = Store(context).use { it.find(initial.id) }
        return synchronized(this) {
            val state = read(context)
            if (active != null || state.id != initial.id) return@synchronized state
            val next = state.recover(saved?.body,freshId())
            if (next != state) write(context,next,true)
            next
        }
    }
}
