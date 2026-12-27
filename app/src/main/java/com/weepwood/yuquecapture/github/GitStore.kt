package com.weepwood.yuquecapture

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

internal val gitChanges = NoteChanges()

/** Only this directory and the explicit quick-capture target are shared by libraries. */
internal class GitLibraries(private val context: Context) {
    companion object {
        private fun preferences(context: Context) =
            context.getSharedPreferences("markdown_libraries",Context.MODE_PRIVATE)
        // Start the same asynchronous load before the launcher/shortcut needs the default.
        fun prepare(context: Context) { preferences(context) }
    }
    private val prefs=preferences(context)
    fun all(): Map<String,String> = prefs.all.mapNotNull { (key,value) ->
        if (gitUuid.matches(key) && value is String) key to value else null
    }.toMap()
    fun default(): String? = prefs.getString("default",null)?.takeIf { gitUuid.matches(it) && prefs.contains(it) }
    fun choose(id: String?) {
        require(id==null || id in all())
        check(prefs.edit().putString("default",id).commit())
        gitChanges.publish()
    }
    fun remember(id: String, title: String) {
        require(gitUuid.matches(id) && title.isNotBlank())
        check(prefs.edit().putString(id,title).commit())
        gitChanges.publish()
    }
    fun createLocal(): String {
        val id = newGitId()
        GitStore(context,id).use { it.put("local","1") }
        remember(id,"本机 Markdown · ${id.take(6)}")
        return id
    }
}

internal data class GitDraft(val id: String,val note: String?,val version: Long,val body: String,val updated: Long,val merging: Boolean = false) {
    override fun toString() = "GitDraft(redacted)"
}
internal data class GitSummary(val key: String,val preview: String,val path: String,val time: Long,
                               val status: String) {
    override fun toString() = "GitSummary(redacted)"
}

private fun databaseName(library: String): String {
    require(gitUuid.matches(library))
    return "markdown-$library.db"
}

/** Each file is its own transaction and authorization boundary. No schema migration of capture.db. */
internal class GitStore(val context: Context, val library: String) :
    SQLiteOpenHelper(context,databaseName(library),null,1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY,v TEXT NOT NULL)")
        db.execSQL("CREATE TABLE bodies(oid TEXT PRIMARY KEY,raw BLOB NOT NULL,bytes INTEGER NOT NULL)")
        db.execSQL("""CREATE TABLE pages(
            id TEXT PRIMARY KEY,path TEXT NOT NULL,body TEXT NOT NULL,base_path TEXT,base TEXT,rev INTEGER NOT NULL,
            updated INTEGER NOT NULL,deleted INTEGER NOT NULL,hidden INTEGER NOT NULL,
            clash TEXT,other_path TEXT,other TEXT,preview TEXT NOT NULL)""")
        db.execSQL("CREATE INDEX pages_by_time ON pages(updated DESC,id)")
        db.execSQL("CREATE TABLE paths(id TEXT NOT NULL,path TEXT NOT NULL,PRIMARY KEY(id,path))")
        db.execSQL("CREATE TABLE drafts(id TEXT PRIMARY KEY,note TEXT,rev INTEGER NOT NULL,raw BLOB NOT NULL,updated INTEGER NOT NULL,merging INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE frozen(id TEXT PRIMARY KEY,rev INTEGER NOT NULL,path TEXT NOT NULL,body TEXT)")
        db.execSQL("CREATE TABLE rescue(id TEXT PRIMARY KEY,label TEXT NOT NULL,path TEXT NOT NULL,body TEXT NOT NULL,at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE imported(source TEXT NOT NULL,version TEXT NOT NULL,target TEXT NOT NULL,PRIMARY KEY(source,version))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("Unsupported Markdown database version")

    val db get() = writableDatabase
    inline fun <T> transaction(block: () -> T): T {
        val handle = db
        handle.beginTransaction()
        try {
            val result = block()
            handle.setTransactionSuccessful()
            return result
        } finally { handle.endTransaction() }
    }
    fun get(key: String): String? = db.rawQuery("SELECT v FROM meta WHERE k=?",arrayOf(key)).use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    fun put(key: String,value: String?) {
        if (value==null) db.delete("meta","k=?",arrayOf(key))
        else db.execSQL("INSERT OR REPLACE INTO meta(k,v) VALUES(?,?)",arrayOf(key,value))
    }
    fun binding(): GitRepo? = get("binding")?.let(GitRepo::decode)
    fun guard(epoch: String) {
        gitRequire(get("epoch")==epoch && get("paused")==null && get("credential")!=null,GitIssue.PAUSED)
    }
    fun cache(raw: String, expected: String? = null): String {
        val bytes = gitBytes(raw)
        val hash = digestGitBlob(bytes)
        if (expected!=null) gitRequire(hash==expected)
        db.execSQL("INSERT OR IGNORE INTO bodies(oid,raw,bytes) VALUES(?,?,?)",arrayOf<Any>(hash,bytes,bytes.size))
        return hash
    }
    // SQLite's UTF-16 bind path can consume a leading BOM. Store bytes, then prefix the SQL
    // result before decoding it. The scalar query also works beyond a CursorWindow's row limit.
    private fun raw(table: String, key: String, id: String) = DatabaseUtils.stringForQuery(db,
        "SELECT '>' || CAST(raw AS TEXT) FROM $table WHERE $key=?",arrayOf(id)).substring(1)
    fun text(hash: String): String {
        val value=raw("bodies","oid",hash)
        gitRequire(digestGitBlob(gitBytes(value))==hash,GitIssue.STORAGE)
        return value
    }
    fun prune() {
        db.execSQL("""DELETE FROM bodies WHERE oid NOT IN
            (SELECT body FROM pages UNION SELECT base FROM pages WHERE base IS NOT NULL
            UNION SELECT other FROM pages WHERE other IS NOT NULL
            UNION SELECT body FROM frozen WHERE body IS NOT NULL UNION SELECT body FROM rescue)""")
    }

    fun write(row: GitNote) {
        check(db.inTransaction())
        val values = ContentValues().apply {
            put("id",row.key); put("path",row.doc.path)
            val hash = cache(row.doc.raw)
            put("body",hash)
            put("base_path",row.base?.path)
            put("base",row.base?.let { if (it==row.doc) hash else cache(it.raw) })
            put("updated",row.updated); put("rev",row.revision)
            put("deleted",if(row.deleted) 1 else 0); put("hidden",if(row.hidden) 1 else 0)
            put("clash",row.conflict?.kind?.name)
            val other = row.conflict?.remote
            put("other_path",other?.path); put("other",other?.let { cache(it.raw) })
            put("preview",row.doc.body.take(350).dropLastWhile { it.isHighSurrogate() })
        }
        check(db.insertWithOnConflict("pages",null,values,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
        db.execSQL("INSERT OR IGNORE INTO paths(id,path) VALUES(?,?)",arrayOf(row.key,row.doc.path))
    }

    private fun decode(c: Cursor): GitNote {
        val doc = GitDoc(c.getString(1),text(c.getString(2)))
        val base = c.getString(4)?.let { if (it==c.getString(2) && doc.path==c.getString(3)) doc
            else GitDoc(c.getString(3),text(it)) }
        val clash = c.getString(9)?.let { kind ->
            GitConflict(Clash.valueOf(kind),c.getString(11)?.let { GitDoc(c.getString(10),text(it)) })
        }
        return GitNote(c.getString(0),doc,base,c.getLong(5),c.getLong(6),c.getInt(7)!=0,c.getInt(8)!=0,clash)
    }
    fun read(id: String): GitNote? = db.rawQuery("SELECT * FROM pages WHERE id=?",arrayOf(id)).use {
        if (it.moveToFirst()) decode(it) else null
    }
    fun records(forSync: Boolean=false): List<GitNote> {
        // Deleted, fully acknowledged rows remain restorable but never participate in planning.
        // Count bytes as decoded per row, including repeated objects, not once per distinct hash.
        val filter=if (forSync) "WHERE NOT (p.deleted=1 AND p.base IS NULL AND p.clash IS NULL)" else ""
        val size=DatabaseUtils.longForQuery(db,"""SELECT coalesce(sum(b.bytes+
            CASE WHEN p.body=p.base AND p.path=p.base_path THEN 0 ELSE coalesce(prev.bytes,0) END+
            coalesce(otherDoc.bytes,0)),0) FROM pages p JOIN bodies b ON p.body=b.oid
            LEFT JOIN bodies prev ON p.base=prev.oid LEFT JOIN bodies otherDoc ON p.other=otherDoc.oid
            $filter""",null)
        gitRequire(size <= 24L * GIT_FILE_LIMIT,GitIssue.SIZE)
        return db.rawQuery("SELECT p.* FROM pages p $filter ORDER BY updated,id",null).use { c ->
            buildList { while(c.moveToNext()) add(decode(c)) }
        }
    }
    fun paths(id: String) = db.rawQuery("SELECT path FROM paths WHERE id=?",arrayOf(id)).use { c ->
        buildList { while(c.moveToNext()) add(c.getString(0)) }
    }
    fun occupied() = db.rawQuery("SELECT path FROM pages",null).use { c ->
        buildSet { while(c.moveToNext()) add(gitPathKey(c.getString(0))) }
    }
    fun summaries(query: String = "", trash: Boolean = false): List<GitSummary> {
        val where = if (trash) "(deleted=1 OR hidden=1) AND clash IS NULL"
            else "((deleted=0 AND hidden=0) OR clash IS NOT NULL)"
        val filter = if (query.isEmpty()) "" else " AND (instr(lower(CAST(b.raw AS TEXT)),lower(?))>0 OR instr(lower(p.path),lower(?))>0)"
        val bound = if (query.isEmpty()) null else arrayOf(query,query)
        val local = binding()==null
        return db.rawQuery("""SELECT p.id,p.preview,p.path,p.updated,p.clash,p.deleted,p.hidden,
            body IS NOT base OR path IS NOT base_path,b.bytes,base
            FROM pages p JOIN bodies b ON p.body=b.oid WHERE $where$filter
            ORDER BY (clash IS NOT NULL) DESC,updated DESC,id""",bound).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val status = when {
                        !c.isNull(4) -> "待处理"
                        c.getInt(5)!=0 -> if (c.isNull(9)) "已删除" else "待同步删除"
                        c.getInt(6)!=0 -> "已隐藏"
                        local -> "仅本机"
                        c.getLong(8)>GIT_FILE_LIMIT -> "超限 · 仅本机"
                        c.getInt(7)!=0 -> "待同步"
                        else -> "已同步"
                    }
                    add(GitSummary(c.getString(0),c.getString(1),c.getString(2),c.getLong(3),status))
                }
            }
        }
    }
    fun saveDraft(draft: GitDraft, previous: GitDraft? = null) = transaction {
        require(gitUuid.matches(draft.id) && '\u0000' !in draft.body)
        if (draft(draft.id)!=previous || read(draft.id)!=null) throw GitStaleEditor()
        val bytes=gitBytes(draft.body)
        db.execSQL("INSERT OR REPLACE INTO drafts(id,note,rev,raw,updated,merging) VALUES(?,?,?,?,?,?)",
            arrayOf<Any?>(draft.id,draft.note,draft.version,bytes,draft.updated,if (draft.merging) 1 else 0))
    }
    fun discardDraft(previous: GitDraft) = transaction {
        if (draft(previous.id)!=previous) throw GitStaleEditor()
        check(db.delete("drafts","id=?",arrayOf(previous.id))==1)
    }
    fun draft(id: String): GitDraft? = db.rawQuery("SELECT note,rev,updated,merging FROM drafts WHERE id=?",arrayOf(id)).use {
        if (!it.moveToFirst()) null
        else GitDraft(id,it.getString(0),it.getLong(1),raw("drafts","id",id),it.getLong(2),it.getInt(3)!=0)
    }
    fun drafts() = db.rawQuery("SELECT id,substr(CAST(raw AS TEXT),1,120),updated FROM drafts ORDER BY updated DESC",null).use { c ->
        buildList { while(c.moveToNext()) add(GitSummary(c.getString(0),c.getString(1),"草稿",c.getLong(2),"仅本机")) }
    }
    fun rescue(doc: GitDoc,label: String,at: Long,id: String = newGitId()) {
        check(db.inTransaction())
        db.execSQL("INSERT OR IGNORE INTO rescue(id,label,path,body,at) VALUES(?,?,?,?,?)",
            arrayOf<Any>(id,label,doc.path,cache(doc.raw),at))
    }
    fun recovered() = db.rawQuery("""SELECT r.id,r.label,r.path,r.at,substr(CAST(b.raw AS TEXT),1,1400)
        FROM rescue r JOIN bodies b ON b.oid=r.body ORDER BY at DESC""",null).use { c ->
        buildList {
            while (c.moveToNext()) {
                val path=c.getString(2)
                // Avoid displaying YAML as the title. Long headers fall back to the filename.
                val plain=runCatching { GitDoc(path,c.getString(4)).body.take(350) }.getOrDefault("")
                add(GitSummary(c.getString(0),plain.dropLastWhile { it.isHighSurrogate() },
                    path,c.getLong(3),c.getString(1)))
            }
        }
    }
    fun rescued(id: String): GitDoc = db.rawQuery("SELECT path,body FROM rescue WHERE id=?",arrayOf(id)).use {
        check(it.moveToFirst()); GitDoc(it.getString(0),text(it.getString(1)))
    }
}
