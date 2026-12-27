package com.weepwood.yuquecapture

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/** Version 9. SQLiteOpenHelper runs this schema upgrade in a single transaction. */
internal fun installAccountSchema(db: SQLiteDatabase, upgrading: Boolean) {
    db.execSQL("ALTER TABLE cloud_cache ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
    db.execSQL("""CREATE TABLE sync_account(
        singleton INTEGER PRIMARY KEY CHECK(singleton=1),
        owner_id INTEGER,
        credential TEXT,
        needs_original INTEGER NOT NULL CHECK(needs_original IN (0,1)),
        CHECK((owner_id IS NULL AND credential IS NULL) OR
              (owner_id IS NOT NULL AND owner_id>0 AND credential IS NOT NULL AND needs_original=0))
    )""")
    // A database predating account binding is not an empty installation merely because
    // credentials are unavailable. Do not attach its queue or cached data to a new user.
    val legacy = upgrading && db.rawQuery("""SELECT EXISTS(SELECT 1 FROM notes)
        OR EXISTS(SELECT 1 FROM cloud_cache) OR EXISTS(SELECT 1 FROM sync_reconciliation)
        OR EXISTS(SELECT 1 FROM remote_presence)""",null).use { it.moveToFirst() && it.getInt(0)!=0 }
    db.execSQL("INSERT INTO sync_account(singleton,needs_original) VALUES(1,?)",arrayOf(if(legacy) 1 else 0))
    db.execSQL("CREATE TABLE sync_pauses(code INTEGER PRIMARY KEY)")
    db.execSQL("""INSERT OR IGNORE INTO sync_pauses(code) SELECT failure_code FROM notes
        WHERE state='blocked' AND failure_code IN (401,403,404,429)""")
    if (upgrading) {
        // Preserve the previously human-confirmed owner. If none is known, do not pick
        // a winner based on row order. Hidden copies stay hidden; no row becomes pending.
        db.execSQL("""UPDATE notes SET receipt_id=remote_id, remote_id=NULL,
            diagnostic='CONFLICTING_RECEIPT',
            state=CASE WHEN state IN ('discarded','remote_deleted','remote_missing') THEN state ELSE 'uncertain' END
            WHERE remote_id IS NOT NULL AND (
                remote_id IN (SELECT remote_id FROM notes WHERE remote_id IS NOT NULL GROUP BY remote_id HAVING COUNT(*)>1)
                OR EXISTS(SELECT 1 FROM sync_reconciliation r WHERE r.remote_id=notes.remote_id AND r.note_id<>notes.id)
            ) AND NOT EXISTS(SELECT 1 FROM sync_reconciliation r WHERE r.note_id=notes.id AND r.remote_id=notes.remote_id)""")
    }
    db.execSQL("CREATE UNIQUE INDEX notes_remote_owner ON notes(remote_id) WHERE remote_id IS NOT NULL")
}

/** The ciphertext is opaque outside TokenVault. Do not include it in logs or backups. */
internal class StoredAccount(val binding: LibraryBinding, val cipher: String?, val pending: List<String>)

private fun SQLiteDatabase.readAccount(includePending: Boolean): StoredAccount {
    val (binding,cipher) = rawQuery(
        "SELECT owner_id,credential,needs_original FROM sync_account WHERE singleton=1",null
    ).use { c ->
        check(c.moveToFirst())
        LibraryBinding(if (c.isNull(0)) null else c.getLong(0),c.getInt(2)!=0) to c.getString(1)
    }
    val pending = if (!includePending || binding.owner != null) emptyList() else
        rawQuery("SELECT id FROM notes WHERE state='pending' ORDER BY id",null).use { c ->
            buildList { while(c.moveToNext()) add(c.getString(0)) }
        }
    return StoredAccount(binding,cipher,pending)
}

internal fun Store.accountSnapshot(includePending: Boolean = false): StoredAccount =
    readableDatabase.readAccount(includePending)

/** Owner and encrypted credential become visible together, or neither does. */
internal fun Store.activateAccount(expected: StoredAccount, owner: Long, cipher: String,
                                   originalVerified: Boolean, consent: Boolean) {
    require(owner > 0 && cipher.isNotBlank())
    val db = writableDatabase
    db.beginTransaction()
    try {
        val current = db.readAccount(true)
        check(current.binding == expected.binding && current.cipher == expected.cipher)
        val binding = current.binding
        if (binding.owner != null && binding.owner != owner) throw AccountMismatch()
        if (binding.requiresOriginal && !originalVerified) throw OriginalCredentialMissing()
        if (!binding.mayConnect(expected.pending,current.pending,consent)) throw QueueChanged()
        check(db.update("sync_account",ContentValues().apply {
            put("owner_id",owner); put("credential",cipher); put("needs_original",0)
        },"singleton=1",null) == 1)
        db.setTransactionSuccessful()
    } finally { db.endTransaction() }
}
