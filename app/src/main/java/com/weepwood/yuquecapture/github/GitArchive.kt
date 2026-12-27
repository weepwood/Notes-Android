package com.weepwood.yuquecapture

import android.content.Context

/** Encrypted content-only snapshots. Neither account state nor executable upload intents travel. */
internal object GitArchive {
    private const val PREFIX = "md1:"
    fun belongs(record: BackupRecord) = record.id.startsWith(PREFIX)
    private fun record(path: String, raw: String, time: Long, state: String): BackupRecord {
        val payload = path + "\n" + raw
        return BackupRecord(PREFIX + digestGitBlob(gitBytes(payload)),payload,time,state)
    }
    private fun decode(record: BackupRecord): GitDoc {
        require(record.id==PREFIX+digestGitBlob(gitBytes(record.body)) && '\n' in record.body)
        val doc = GitDoc(record.body.substringBefore('\n'),record.body.substringAfter('\n'))
        doc.stableId
        return doc
    }
    internal data class Part(val entries: List<Entry>,val bytes: Long,val number: Int,val total: Int)
    internal data class Entry(val path: String,val hash: String?,val at: Long,val state: String,
                              val bytes: Long,val draftId: String? = null) {
        override fun toString() = "ArchiveEntry(redacted)"
    }

    /** Plan from references only. Long text, rescue copies and drafts are loaded one part at a time. */
    private fun GitStore.catalogue(): List<Part> {
        val refs=linkedMapOf<Pair<String,String?>,Entry>()
        db.rawQuery("""SELECT r.path,r.oid,r.at,r.state,b.bytes FROM (
            SELECT path,body AS oid,updated AS at,0 AS rank,
                CASE WHEN deleted OR hidden THEN 'discarded' WHEN clash IS NOT NULL THEN 'uncertain'
                WHEN body IS NOT base OR path IS NOT base_path THEN 'pending' ELSE 'sent' END AS state
                FROM pages
            UNION ALL SELECT base_path,base,updated,1,'restored' FROM pages WHERE clash IS NOT NULL AND base IS NOT NULL
            UNION ALL SELECT other_path,other,updated,2,'restored' FROM pages WHERE other IS NOT NULL
            UNION ALL SELECT path,body,at,3,'restored' FROM rescue
            UNION ALL SELECT path,body,0,4,'uncertain' FROM frozen WHERE body IS NOT NULL
            ) r LEFT JOIN bodies b ON r.oid=b.oid ORDER BY r.path,r.oid,r.rank,r.at DESC""",null).use { c ->
            while (c.moveToNext()) {
                gitRequire(!c.isNull(4),GitIssue.STORAGE)
                val ref=Entry(c.getString(0),c.getString(1),c.getLong(2),c.getString(3),c.getLong(4))
                refs.putIfAbsent(ref.path to ref.hash,ref)
            }
        }
        db.rawQuery("SELECT id,updated,length(CAST(raw AS BLOB)) FROM drafts ORDER BY id",null).use { c ->
            while (c.moveToNext()) {
                val id=c.getString(0)
                val path="notes/草稿--$id.md"
                refs[path to null]=Entry(path,null,c.getLong(1),"draft",c.getLong(2)+160,id)
            }
        }
        val parts=mutableListOf<Part>()
        var entries=mutableListOf<Entry>()
        var size=4L
        fun flush() {
            if (entries.isEmpty()) return
            parts+=Part(entries,size,parts.size+1,0)
            entries=mutableListOf()
            size=4L
        }
        for (entry in refs.values) {
            // Account conservatively for record headers, state after recovery and the content ID.
            val cost=entry.bytes+gitBytes(entry.path).size+96
            if (entries.size==BackupCodec.MAX_ROWS || size+cost>8L*GIT_FILE_LIMIT) flush()
            if (cost+4>8L*GIT_FILE_LIMIT) throw ArchiveProblem("有单篇内容超过加密备份上限，请先拆分正文或草稿。")
            entries+=entry
            size+=cost
        }
        flush()
        return parts.map { it.copy(total=parts.size) }
    }

    fun parts(context: Context,library: String) = GitStore(context,library).use { s ->
        s.transaction { s.catalogue() }
    }

    fun export(context: Context, library: String, selected: Part?=null): List<BackupRecord> =
        GitStore(context,library).use { store ->
            store.transaction {
                val parts=store.catalogue()
                if (parts.isEmpty() && selected==null) return@transaction emptyList()
                val part=if (selected==null)
                    parts.singleOrNull() ?: throw ArchiveProblem("请按分卷分别导出。")
                else {
                    if (parts.getOrNull(selected.number-1)!=selected) throw ArchiveProblem("笔记库已变化，请重新确认分卷。")
                    selected
                }
                part.entries.map { item ->
                    val raw=if (item.hash==null) {
                        val d=checkNotNull(store.draft(checkNotNull(item.draftId)))
                        val file=GitDoc.create(d.body.ifBlank { "草稿" },d.updated,emptySet(),d.id)
                        file.raw.removeSuffix(file.body)+d.body
                    } else store.text(item.hash)
                    record(item.path,raw,item.at,item.state)
                }.distinctBy { it.id }.also(BackupCodec::layout)
            }
        }

    private fun plan(store: GitStore, records: List<BackupRecord>): ArchivePlan.Merge {
        if (records.any { !belongs(it) }) throw ArchiveProblem("请选择 Markdown 笔记库的备份。原有小记备份请在语雀设置中恢复。")
        // Conflict snapshots use random keys. Match their path and bytes too, so restoring a
        // backup of this very device cannot duplicate originals already in the recovery area.
        val saved=store.db.rawQuery("SELECT path,body FROM rescue",null).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }.toMutableSet()
        val additions = records.filter { record ->
            val doc=decode(record)
            saved.add(doc.path to digestGitBlob(gitBytes(doc.raw)))
        }
        return ArchivePlan.Merge(additions,records.size-additions.size,0)
    }

    fun preview(context: Context, library: String, records: List<BackupRecord>) =
        GitStore(context,library).use { store -> store.transaction { plan(store,records) } }

    fun restore(context: Context, library: String, records: List<BackupRecord>, preview: ArchivePlan.Merge) =
        GitStore(context,library).use { store ->
            store.transaction {
                if (plan(store,records)!=preview) throw ArchiveProblem("恢复区已变化，请重新预览。")
                for (row in preview.additions) store.rescue(decode(row),"备份恢复",row.created,row.id)
                LocalArchiveRepository.ImportResult(preview.additions.size,preview.existing,0)
            }
        }
}
