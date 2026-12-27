package com.weepwood.yuquecapture

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase

/** Back up only content this app owns locally. No cloud cache, account data, or receipts. */
internal object LocalArchiveRepository {
    data class ImportResult(val inserted: Int, val existing: Int, val conflictsKept: Int)

    fun snapshot(context: Context): List<BackupRecord> {
        val source = readStable(context)
        return ArchivePlan.compose(source.notes, source.draft)
    }

    fun preview(context: Context, records: List<BackupRecord>): ArchivePlan.Merge {
        val source = readStable(context)
        return ArchivePlan.merge(source.notes, source.draft, records)
    }

    private fun readStable(context: Context) = Store(context).use { store ->
        val db = store.readableDatabase
        ArchivePlan.readStable({ DraftJournal.archiveDraft(context) }, {
            // Cursor windows may be refilled; pin both the limits and all windows to one transaction.
            db.beginTransactionNonExclusive()
            try {
                val notes = readNotes(db)
                db.setTransactionSuccessful()
                notes
            } finally { db.endTransaction() }
        }, DraftJournal::unchanged)
    }

    private fun readNotes(db: SQLiteDatabase): List<BackupRecord> {
        // Check length in SQLite, before asking a CursorWindow to materialize large text.
        val limit = BackupCodec.MAX_ROWS + 1
        db.rawQuery(
            "SELECT COUNT(*), SUM(n), MAX(n) FROM " +
                "(SELECT length(CAST(body AS BLOB)) AS n FROM notes LIMIT $limit)", null
        ).use { rows ->
            check(rows.moveToFirst())
            BackupCodec.checkLimits(rows.getLong(0), rows.getLong(1), rows.getLong(2))
        }
        return db.rawQuery("SELECT id, ${windowText("body")}, created, state FROM notes ORDER BY id LIMIT $limit", null).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val id = rows.getString(0)
                    val text = rows.getString(1) ?: db.fullText("notes","body",id)
                    add(BackupRecord(id,text,rows.getLong(2),rows.getString(3)))
                }
            }
        }
    }

    fun restore(context: Context, records: List<BackupRecord>, preview: ArchivePlan.Merge? = null): ImportResult {
        val draft = DraftJournal.archiveDraft(context)
        val result = Store(context).use { store ->
            restoreTransaction(store.writableDatabase, records, draft.state, preview) {
                DraftJournal.unchanged(draft.version)
            }
        }
        if (result.inserted > 0) noteChanges.publish()
        return result
    }

    internal fun restoreTransaction(
        db: SQLiteDatabase, records: List<BackupRecord>, draft: DraftState? = null,
        preview: ArchivePlan.Merge? = null, current: () -> Boolean = { true }
    ): ImportResult {
        db.beginTransaction()
        try {
            val plan = ArchivePlan.merge(readNotes(db), draft, records)
            if (preview != null && plan != preview) throw ArchiveProblem("本地记录已变化，请重新预览后恢复。")
            for (row in plan.additions) {
                db.insertOrThrow("notes", null, ContentValues().apply {
                    put("id", row.id); put("body", row.body); put("created", row.created)
                    put("state", row.state)
                })
            }
            verifyInserted(db, plan.additions)
            if (!current()) throw ArchiveProblem("草稿已变化，本次恢复已取消，请重新预览。")
            db.setTransactionSuccessful()
            return ImportResult(plan.additions.size, plan.existing, plan.conflictsKept)
        } finally { db.endTransaction() }
    }

    // A successful INSERT alone does not prove later Android cursors can read the row.
    private fun verifyInserted(db: SQLiteDatabase, additions: List<BackupRecord>) {
        if (additions.isEmpty()) return
        val remaining = additions.associateByTo(hashMapOf()) { it.id }
        db.rawQuery("SELECT id, ${windowText("body")}, created, state FROM notes WHERE state IN ('restored','discarded')", null)
            .use { rows ->
                while (rows.moveToNext()) {
                    val expected = remaining.remove(rows.getString(0)) ?: continue
                    val text = rows.getString(1) ?: db.fullText("notes","body",expected.id)
                    check(text == expected.body && rows.getLong(2) == expected.created &&
                        rows.getString(3) == expected.state)
                }
            }
        check(remaining.isEmpty())
    }
}
