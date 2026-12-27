package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class GitPlanTest {
    private val id = "5ac0d7e8-641b-47f7-9110-822fe9c18758"
    private val doc = GitDoc.create("# 试写\n一段\n",1,emptySet(),id)
    private val local = doc.edit("手机\n",id,2)
    private val web = doc.edit("电脑\n",id,3)
    private val row = GitNote("row",doc,doc,1,5)
    private fun compare(r: GitNote,vararg files: GitDoc) =
        GitPlanner.compare(listOf(r), GitIndex(files.toList()),42)

    @Test fun markdownIsDeterministicAndPortable() {
        assertEquals("notes/1970/01/试写--5ac0d7e8.md",doc.path)
        assertEquals(id,doc.stableId)
        assertEquals("试写",doc.title)
        assertEquals(doc,doc.edit(doc.body,id,9))
        assertTrue(GitDoc.create("😀".repeat(90),3,emptySet()).path.endsWith(".md"))
        assertFalse(validGitPath("notes/../.github/workflows/file.md"))
        assertFalse(validGitPath("notes/.foo/x.md"))
        assertFalse(validGitPath("notes/a\\b.md"))
        assertFalse(validGitPath("notes/CON.md"))
        assertFalse(validGitPath("notes/picture.png"))
        assertTrue(validGitPath("notes/日记/周记.MD"))
    }

    @Test fun existingMetadataIsNotRebuilt() {
        val raw = "\uFEFF---\r\n# 注释\r\ntags: [a, b]\r\nmemo: |\r\n  字段\r\n---\r\n\r\n正文\r\n"
        val initial = GitDoc(doc.path,raw)
        assertNull(initial.stableId)
        val revised = initial.edit("\n修改\n",id,5)
        assertEquals(raw.replaceFirst("---\r\n","---\r\nnotes_id: \"$id\"\r\n").replace("正文","修改"),revised.raw)
        assertEquals(revised,revised.edit(revised.body,id,9))
        val copy = revised.duplicate(newGitId(),4,setOf(gitPathKey(revised.path)))
        assertNotEquals(revised.stableId,copy.stableId)
        assertEquals(revised.raw.replace(id,copy.stableId!!),copy.raw)
    }

    @Test fun invalidHeadersAreNotSilentlyRepaired() {
        listOf("---\nnotes_id: wrong\n---\n", "---\nnotes_id: $id\nnotes_id: $id\n---\n",
            "---\nnot closed\n", "---\n'notes_id': $id\n---\n", "version https://git-lfs.github.com/spec/v1",
            "body\u0000bytes").forEach { text ->
            assertThrows(GitFormatError::class.java) { GitDoc(doc.path,text).stableId }
        }
    }

    @Test fun emptyVaultWillPullWithoutPublishing() {
        val plan = GitPlanner.compare(emptyList(),GitIndex(listOf(doc)),10)
        assertEquals(doc,plan.updated.single().base)
        assertTrue(plan.writes.isEmpty())
        assertTrue(compare(row,doc).updated.isEmpty())
        assertTrue(compare(row,doc).writes.isEmpty())
    }

    @Test fun localPushAndOtherDevicePull() {
        val edited = row.copy(doc=local)
        assertEquals(local,compare(edited,doc).writes.single().doc)
        assertEquals(web,compare(row,web).updated.single().doc)
        val same = compare(edited,local)
        assertFalse(same.updated.single().pending)
        assertTrue(same.writes.isEmpty())
    }

    @Test fun concurrentEditsRetainAllThreeCopies() {
        val plan = compare(row.copy(doc=local),web)
        val stored = plan.updated.single()
        assertEquals(local,stored.doc)
        assertEquals(doc,stored.base)
        assertEquals(web,stored.conflict?.remote)
        assertEquals(Clash.EDIT,stored.conflict?.kind)
        assertTrue(plan.writes.isEmpty())
        assertTrue(compare(stored,web).updated.isEmpty())
    }

    @Test fun movesFollowStableIdentityOnly() {
        val moved = doc.copy(path="notes/周末/已改名.md")
        val plan = compare(row.copy(doc=local),moved)
        assertEquals(moved.path,plan.writes.single().path)
        assertEquals(local.raw,plan.writes.single().doc!!.raw)
        assertEquals(moved,plan.updated.single().base)
        assertEquals(Clash.EDIT,compare(row.copy(doc=local),web.copy(path=moved.path)).updated.single().conflict?.kind)
        val plain = GitDoc("notes/old.md","plain")
        val maybe = compare(row.copy(base=plain,doc=plain),plain.copy(path="notes/new.md"))
        assertTrue(maybe.writes.isEmpty())
        assertEquals(Clash.MISSING,maybe.updated.first().conflict?.kind)
    }

    @Test fun deletionsNeedConfirmedBaseline() {
        assertTrue(compare(row).updated.single().gone)
        assertEquals(Clash.DELETE,compare(row.copy(doc=local)).updated.single().conflict?.kind)
        val delete = row.copy(deleted=true)
        assertEquals(Clash.DELETE,compare(delete,web).updated.single().conflict?.kind)
        assertNull(compare(delete,doc).writes.single().doc)
        assertTrue(compare(delete).updated.single().gone)
        val partial = GitPlanner.compare(listOf(row),GitIndex(emptyList(),setOf(doc.path)),4)
        assertFalse(partial.updated.single().deleted)
        assertTrue(partial.writes.isEmpty())
    }

    @Test fun duplicateAndPathCollisionSuspendWrites() {
        val dup = doc.copy(path="notes/conflict.md")
        val plan = compare(row.copy(doc=local),doc,dup)
        assertTrue(plan.writes.isEmpty())
        assertTrue(plan.updated.all { it.conflict?.kind == Clash.BLOCKED })
        val replaced = doc.copy(raw=doc.raw.replace(id,newGitId()))
        assertEquals(Clash.IDENTITY,compare(row,replaced).updated.single().conflict?.kind)
    }

    @Test fun batchFrozenWhileEditingAgain() {
        val sent = compare(row.copy(doc=local),doc).writes.single()
        val latest = row.copy(doc=web,revision=2)
        val ack = latest.confirmed(sent,10)
        assertEquals(local,ack.base)
        assertEquals(web,ack.doc)
        assertTrue(ack.pending)
        assertEquals(web,compare(ack,local).writes.single().doc)
    }

    @Test fun largeBatchAndMassDeletionAreBounded() {
        val rows = (0..44).map { GitNote(newGitId(),GitDoc.create("小记 $it",3,emptySet()),null,1,3) }
        val plan = GitPlanner.compare(rows,GitIndex(emptyList()),4)
        assertEquals(20,plan.writes.size)
        assertTrue(plan.remaining)
        val missing = GitPlanner.compare(rows.map { it.copy(base=it.doc) },GitIndex(emptyList()),5)
        assertTrue(missing.updated.all { it.conflict?.kind==Clash.MISSING && !it.deleted })
    }

    @Test fun unchangedTenThousandFiles() {
        val docs = (1..10000).map { GitDoc.create("第 $it 篇",1,emptySet()) }
        val first = GitPlanner.compare(emptyList(),GitIndex(docs),1)
        assertEquals(10000,first.updated.size)
        val second = GitPlanner.compare(first.updated,GitIndex(docs),2)
        assertTrue(second.writes.isEmpty() && second.updated.isEmpty())
    }

    @Test fun duplicateFilesCanBeRepairedWithoutPhantomRows() {
        val extra = doc.copy(path="notes/重复副本.md")
        val broken = GitIndex(listOf(doc,extra))
        val initial = GitPlanner.compare(emptyList(),broken,1)
        assertEquals(2,initial.quarantined)
        assertTrue(initial.updated.isEmpty())
        val before = row.copy(doc=local)
        val conflict = GitPlanner.compare(listOf(before),broken,2).updated.single()
        assertEquals(Clash.BLOCKED,conflict.conflict?.kind)
        assertTrue(GitPlanner.compare(listOf(conflict),broken,3).updated.isEmpty())
        val fixed = compare(conflict,doc)
        assertNull(fixed.updated.single().conflict)
        assertEquals(local,fixed.writes.single().doc)
        val imported = GitPlanner.compare(initial.updated,GitIndex(listOf(doc)),4)
        assertEquals(doc,imported.updated.single().doc)
    }

    @Test fun occupiedParentsAndDirectoriesBlockUploads() {
        val fresh = row.copy(base=null)
        for (index in listOf(
            GitIndex(emptyList(),nonNotes=setOf("notes/1970")),
            GitIndex(emptyList(),directories=setOf(gitPathKey(doc.path)))
        )) {
            val plan = GitPlanner.compare(listOf(fresh),index,1)
            assertEquals(Clash.BLOCKED,plan.updated.single().conflict?.kind)
            assertTrue(plan.writes.isEmpty())
        }
    }

    @Test fun oneRemoteFileCannotBeAdoptedTwice() {
        val other = GitDoc.create("second",2,emptySet())
        val second = GitNote("two",other,other,1,1)
        val moved = doc.copy(path=other.path)
        val index = GitIndex(listOf(moved))
        val plan = GitPlanner.compare(listOf(row,second),index,2)
        assertEquals(moved,plan.updated.first().doc)
        assertEquals(Clash.IDENTITY,plan.updated.last().conflict?.kind)
        assertNull(plan.updated.last().conflict?.remote)
        assertTrue(plan.writes.isEmpty())
        assertTrue(GitPlanner.compare(plan.updated,index,3).updated.isEmpty())
    }

    @Test fun concurrentFirstEditsOfPlainTextNeverReassignAnId() {
        val plain = GitDoc("notes/其他工具.md","plain")
        val ours = plain.edit("手机",id,1)
        val theirs = plain.edit("电脑",newGitId(),1)
        val plan = compare(row.copy(base=plain,doc=ours),theirs)
        assertTrue(plan.writes.isEmpty())
        assertEquals(Clash.IDENTITY,plan.updated.single().conflict?.kind)
    }

    @Test fun readingKeepsLocalLinksInsideTheCurrentLibrary() {
        val path="notes/专题/阅读.md"
        assertEquals("notes/我的 笔记.md",gitRelativeTarget(path,"../我的%20笔记.md#第一段"))
        assertEquals("notes/专题/这里.md",gitRelativeTarget(path,"./这里.md"))
        listOf("../../README.md","%2e%2e/%2e%2e/secret.md","/notes/a.md","//example.org/a.md",
            "file:///a.md","content://notes/b.md","https://example.org/x.md","./.hidden.md","folder/a.png",
            "a.md?mode=delete","bad\\file.md","../.notes/vault.json").forEach {
            assertNull(it,gitRelativeTarget(path,it))
        }
    }

    @Test fun markdownReaderNeverInterpretsHtmlOrLoadsImages() {
        val path="notes/专题/阅读.md"
        val text="# 标题\n- [x] **完成**\n> 摘记\n\n[笔记](../总览.md)\n" +
            "![配图](https://example.org/a.png) [网址](https://example.org)\n" +
            "[不可打开](javascript:ignored)\n```md\n[保留](../不可打开.md)\n```\n<script>text</script>"
        val result=GitReading.render(path,text)
        assertTrue(result.text.startsWith("标题\n☑  完成\n摘记"))
        assertTrue(result.text.contains("<script>text</script>"))
        assertTrue(result.text.contains("[保留](../不可打开.md)"))
        assertFalse(result.text.contains("a.png"))
        assertEquals("notes/总览.md",result.marks.single { it.kind=="git-note" }.target)
        assertEquals("https://example.org",result.marks.single { it.kind=="link" }.target)
        assertTrue(result.marks.all { it.start in 0 until it.end && it.end<=result.text.length })
        val huge="*".repeat(400100)
        assertEquals(huge,GitReading.render(path,huge).text)
    }

    @Test fun anAbsentRootDoesNotRetireTheLastCleanNote() {
        val empty=GitIndex(emptyList(),missingRoot=true)
        val uncertain=GitPlanner.compare(listOf(row),empty,80)
        val review=uncertain.updated.single()
        assertEquals(Clash.MISSING,review.conflict?.kind)
        assertEquals(doc,review.doc)
        assertFalse(review.deleted)
        assertTrue(uncertain.writes.isEmpty())
        // A genuinely new library also has no notes/ directory.
        assertEquals(doc,GitPlanner.compare(listOf(row.copy(base=null)),empty,82).writes.single().doc)
        assertTrue(GitPlanner.compare(listOf(row.copy(deleted=true)),empty,82).updated.single().gone)
    }
}
