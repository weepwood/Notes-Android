package com.weepwood.yuquecapture

import android.content.Context
import java.util.UUID

/**
 * One process-local writer for the durable draft. A saved note retains its UUID even if
 * the process dies between inserting it into SQLite and clearing the draft.
 */
internal object DraftJournal {
    private var active: String? = null
    private fun prefs(context: Context) = context.getSharedPreferences("draft",Context.MODE_PRIVATE)
    private fun freshId() = UUID.randomUUID().toString()
    @Synchronized fun read(context: Context): DraftState {
        val p = prefs(context)
        val id = p.getString("id",null) ?: freshId().also { p.edit().putString("id",it).apply() }
        return DraftState(id,p.getString("body","").orEmpty(),p.getString("queued_share","").orEmpty(),p.getBoolean("save_started",false))
    }
    private fun write(context: Context,state: DraftState,durable: Boolean = false) {
        val edit = prefs(context).edit().putString("id",state.id).putString("body",state.body)
            .putBoolean("save_started",state.saving)
        if(state.queued.isEmpty()) edit.remove("queued_share") else edit.putString("queued_share",state.queued)
        if(durable) check(edit.commit()) { "Draft journal write failed" } else edit.apply()
    }
    @Synchronized fun update(context: Context,id: String,body: String) {
        val current = read(context)
        if (current.id == id && active == null && !current.saving) write(context,current.copy(body=body))
    }
    @Synchronized fun share(context: Context,text: String,defer: Boolean): DraftState {
        val next = read(context).withShare(text,defer || active != null)
        write(context,next)
        return next
    }
    @Synchronized fun begin(context: Context,id: String,body: String): Boolean {
        val current = read(context)
        if(active != null || current.saving || current.id != id || body.isBlank()) return false
        write(context,current.copy(body=body,saving=true))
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
    @Synchronized fun recover(context: Context): DraftState {
        val state = read(context)
        check(active == null)
        if(state.body.isEmpty() && state.queued.isEmpty() && !state.saving) return state
        val saved = Store(context).use { it.find(state.id) }
        val next = state.recover(saved?.body,freshId())
        if(next != state) write(context,next,true)
        return next
    }
}
