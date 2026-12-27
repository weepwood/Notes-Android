package com.weepwood.yuquecapture

import android.content.Context
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import okhttp3.Protocol
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject

internal fun githubChecks(ctx: Context) = listOf<Pair<String,()->Unit>>(
    "github-browser-pkce" to { loginPkce() },
    "github-app-link-boundary" to { appLinkBoundary() },
    "github-auth-revocation" to { interruptedRefresh(ctx) },
    "github-remote-errors" to { refusedOperations(ctx) },
    "github-root-removal" to { missingRoot(ctx) },
    "github-full-storage" to { storageQuota(ctx) },
    "github-post-storage-interruption" to { receiptWriteFailure(ctx) },
    "github-https" to { gitTls() },
    "github-installation" to { gitPermissions(ctx) },
    "github-refresh-and-rotation" to { gitRefresh(ctx) },
    "github-private-store" to { privateStore(ctx) },
    "github-dual-direction" to { roundTrip(ctx) },
    "github-conflicts-and-rename" to { conflicts(ctx) },
    "github-uncertain" to { noBlindRetry(ctx) },
    "github-stale" to { lateWrites(ctx) },
    "github-immutable-scan" to { stagedIndex(ctx) },
    "github-split-download" to { partialDownload(ctx) },
    "github-draft-and-import" to { draftsAndCopy(ctx) },
    "github-delete-and-restore" to { deletion(ctx) },
    "github-duplicate-draft" to { simultaneousDrafts(ctx) },
    "github-rejected-downloads" to { invalidDownloads(ctx) },
    "github-archive-volumes" to { archiveVolumes(ctx) },
    "github-archive-encrypted" to { markdownArchive(ctx) },
    "github-manual-merge" to { manualMerge(ctx) },
    "github-byte-preserving-database" to { markdownBytes(ctx) },
    "github-long-markdown" to { largeMarkdown(ctx) },
    "github-trash-capacity" to { trashCapacity(ctx) },
    "github-local-library-copy" to { localCopy(ctx) },
    "github-race-initialization" to { initialRace(ctx) },
    "github-poll-debounce" to { debounce(ctx) }
)
private fun grant() = obj("access_token" to newGitId(),"refresh_token" to newGitId(),
    "expires_in" to 28800,"refresh_token_expires_in" to 15552000)

private fun loginPkce() {
    var challenge = ""
    var count = 0
    var clock = 100L
    val auth = GitOAuth(GitTransport { path,post ->
        count++
        val data = checkNotNull(post)
        when(path) {
            "/v1/start" -> {
                challenge = data.string("challenge")
                GitResponse(200,obj("session" to "s".repeat(43),"open" to "o".repeat(43)).toString())
            }
            "/v1/exchange" -> {
                val expected = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(gitBytes(data.string("verifier"))))
                check(expected==challenge && data.string("session")=="s".repeat(43))
                check(!data.has("client_secret"))
                GitResponse(200,grant().toString())
            }
            else -> error("unexpected route")
        }
    },{clock})
    val flow = auth.start()
    check(!flow.browser.contains(flow.verifier) && !flow.browser.contains(flow.session))
    check(auth.exchange(LoginFlow.decode(flow.encode()),"92011455").isApp)
    check(auth.exchange(flow,"t".repeat(43)).refresh!=null)
    assertIssue(GitIssue.PIN) { auth.exchange(flow,"bad") }
    clock+=700000
    assertIssue(GitIssue.LOGIN) { auth.exchange(flow,"92011455") }
    check(count==3)
}

private fun gitTls() {
    val host="127.0.0.1"
    val cert=HeldCertificate.Builder().addSubjectAlternativeName(host).build()
    val tls=HandshakeCertificates.Builder().heldCertificate(cert).build()
    val trusted=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
    MockWebServer().use { server ->
        server.protocols=listOf(Protocol.HTTP_1_1)
        server.useHttps(tls.sslSocketFactory(),false)
        server.start(InetAddress.getByName(host),0)
        val wire=GitHttps.testOnly { url ->
            check(url.host=="api.github.com")
            (URL("https://$host:${server.port}${url.file}").openConnection(Proxy.NO_PROXY) as HttpsURLConnection)
                .apply { sslSocketFactory=trusted.sslSocketFactory() }
        }
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location","https://example.invalid"))
        assertIssue(GitIssue.CHANGED) { wire.request("/user",null).checked() }
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After","30"))
        val retry = wire.request("/user",null)
        check(retry.limitAt>System.currentTimeMillis())
        assertIssue(GitIssue.THROTTLE) { retry.checked() }
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setBody("{}"))
        check(runCatching { wire.request("/graphql",obj("query" to "fixture")).json() }.isFailure)
        repeat(3) { check(server.takeRequest(1,TimeUnit.SECONDS)?.getHeader("Authorization")==null) }
        check(server.requestCount==3)
    }
}

private fun gitPermissions(ctx: Context) {
    val cloud = FixtureGit()
    val preview = cloud.api.preview()
    check(preview.repo.installation==23L && preview.tree.extraRootItems==0)
    cloud.advance(mapOf("other/data.txt" to "ignore",".github/workflows/old.yml" to "example"))
    check(cloud.api.preview().tree.extraRootItems==2)
    assertIssue(GitIssue.THROTTLE) { GitResponse(403,"secondary rate limit").checked() }
    assertIssue(GitIssue.PERMISSION) { GitResponse(403,"permission denied").checked() }
    cloud.accessAll=true
    assertIssue(GitIssue.CONSENT) { cloud.api.verify(preview.repo) }
    cloud.accessAll=false
    withGitLibrary(ctx,cloud) { store ->
        cloud.private=false
        assertIssue(GitIssue.PRIVATE) { store.step(cloud) }
        cloud.private=true; cloud.archives=true
        assertIssue(GitIssue.PRIVATE) { store.step(cloud) }
        cloud.archives=false; cloud.owner=99
        assertIssue(GitIssue.CHANGED) { store.step(cloud) }
        check(cloud.writes==0)
    }
}
private fun gitRefresh(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        val original=GitGrant(newGitId(),newGitId(),1,99999)
        s.install(cloud.api.preview(),original)
        val epoch=s.get("epoch")!!
        val next=grant()
        var calls=0
        val oauth=GitOAuth(GitTransport { path,b ->
            check(path=="/v1/refresh" && b!!.string("refresh_token")==original.refresh)
            calls++
            GitResponse(200,next.toString())
        },{100L})
        val issuer=checkNotNull(s.get("issuer"))
        s.put("issuer","changed.invalid/other-app")
        assertIssue(GitIssue.LOGIN) { s.authorize(epoch,oauth,clock={100L}) }
        check(calls==0)
        s.put("issuer",issuer)
        val fresh=s.authorize(epoch,oauth,clock={100L})
        check(fresh.refresh==next.string("refresh_token"))
        check(s.authorize(epoch,oauth,clock={101L}).access==fresh.access && calls==1)
        val failure=GitOAuth(GitTransport { _,_ -> throw java.io.IOException() },{200L})
        assertIssue(GitIssue.LOGIN) { s.authorize(epoch,failure,true,{200L}) }
        assertIssue(GitIssue.LOGIN) { s.authorize(epoch,oauth,clock={201L}) }
        check(calls==1)
        s.pause(true)
        check(s.get("issuer")==null && s.get("credential")==null)
    }
}
private fun privateStore(ctx: Context) {
    val cloud=FixtureGit()
    Store(ctx).use { it.add("yuque","只属于语雀") }
    withGitLibrary(ctx,cloud) { a ->
        val id=a.newTest("一条独立记录")
        val epoch=a.get("epoch")!!
        val sealed=a.get("credential")!!
        check(!sealed.contains(a.authorize(epoch).access))
        withGitLibrary(ctx,cloud) { b ->
            assertIssue(GitIssue.LOGIN) { GitKeys.open(b.library,sealed) }
            check(b.read(id)==null && b.records().isEmpty())
        }
        a.pause(true)
        check(a.get("credential")==null && a.read(id)!!.pending)
        assertIssue(GitIssue.PAUSED) { a.guard(epoch) }
    }
    Store(ctx).use { check(it.stateCounts()==mapOf("pending" to 1)) }
}
private fun roundTrip(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { a ->
        check(a.step(cloud))
        val ids=(1..24).map { a.newTest("合成记录 $it") }
        check(a.step(cloud) && a.counts().waiting==4L)
        check(!a.step(cloud))
        check(a.summaries("记录 24").size==1)
        withGitLibrary(ctx,cloud) { b ->
            check(!b.step(cloud))
            check(a.records().map { it.doc }.toSet()==b.records().map { it.doc }.toSet())
            val key=ids.first()
            val target=a.read(key)!!
            val other=b.records().single { it.doc.path==target.doc.path }
            b.editTest(other,"修改后的文字 ✅")
            check(!b.step(cloud) && !a.step(cloud))
            check(a.read(key)!!.doc.body=="修改后的文字 ✅")
            check(!a.step(cloud) && cloud.writes==4)
        }
        check(cloud.files["README.md"]=="fixture")
    }
}
private fun conflicts(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { a ->
        a.step(cloud)
        val key=a.newTest("最早")
        a.step(cloud)
        val note=a.read(key)!!
        a.editTest(note,"手机")
        val moved="notes/电脑改名.md"
        cloud.advance(mapOf(note.doc.path to null,moved to note.doc.raw))
        a.step(cloud)
        val now=a.read(key)!!
        check(now.doc.path==moved && now.doc.body=="手机" && cloud.files[moved]==now.doc.raw)
        a.editTest(now,"手机2")
        val changed=now.doc.edit("电脑",key,4)
        cloud.advance(mapOf(moved to changed.raw))
        a.step(cloud)
        val c=a.read(key)!!
        check(c.conflict?.remote==changed && c.doc.body=="手机2" && c.base==now.doc)
        a.resolve(key,c.revision,GitChoice.BOTH)
        a.step(cloud)
        check(a.records().map { it.doc.body }.toSet()==setOf("手机2","电脑"))
        check(a.records().map { it.doc.stableId }.distinct().size==2)
        check(a.recovered().size==2 && a.recovered().map { it.preview }.toSet()==setOf("手机2","电脑"))
    }
}
private fun noBlindRetry(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { a ->
        a.step(cloud)
        val key=a.newTest("回执一")
        cloud.loseResponse=true
        assertIssue(GitIssue.UNCERTAIN) { a.step(cloud) }
        val batch=a.frozen()!!
        check(batch.changes.single().key==key)
        cloud.loseResponse=false
        val original=a.read(key)!!.doc
        cloud.advance(mapOf(original.path to original.edit("回执后另改",key,4).raw))
        GitStore(ctx,a.library).use { fresh ->
            check(!fresh.step(cloud))
            check(fresh.frozen()==null && cloud.writes==2)
            check(fresh.read(key)!!.doc.body=="回执后另改")
            val fake=GitBatch(newGitId(),cloud.head,null,batch.changes)
            fresh.transaction { fresh.freeze(fake) }
            repeat(2) { assertIssue(GitIssue.UNCERTAIN) { fresh.step(cloud) } }
            check(cloud.writes==2 && fresh.frozen()==fake)
        }
    }
}
private fun lateWrites(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        s.step(cloud)
        val key=s.newTest("初稿")
        cloud.refuse=true
        assertIssue(GitIssue.HEAD) { s.step(cloud) }
        check(s.frozen()==null && s.read(key)!!.pending)
        cloud.refuse=false
        cloud.onPublish={ s.editTest(s.read(key)!!,"发出后更新") }
        check(s.step(cloud))
        val next=s.read(key)!!
        check(next.doc.body=="发出后更新" && next.base?.body=="初稿" && next.pending)
        cloud.onPublish={ s.pause(false) }
        assertIssue(GitIssue.PAUSED) { s.step(cloud) }
        check(s.read(key)!!.pending && s.frozen()!=null)
        cloud.onPublish=null
        s.put("paused",null)
        check(!s.step(cloud) && s.frozen()==null && !s.read(key)!!.pending)
    }
}
private fun partialDownload(ctx: Context) {
    val cloud=FixtureGit()
    val files=(1..4).map { GitDoc.create("note $it",1,emptySet()) }
    cloud.advance(files.associate { it.path to it.raw })
    withGitLibrary(ctx,cloud) { s ->
        check(s.step(cloud))
        cloud.truncated=true
        repeat(3) {
            assertIssue(GitIssue.PARTIAL) { s.step(cloud,1) }
            check(s.records().isEmpty() && cloud.writes==1)
        }
        check(!s.step(cloud,1) && s.records().size==4)
        cloud.advance(mapOf(files.first().path to null))
        cloud.breakReads=true
        assertIssue(GitIssue.NETWORK) { s.step(cloud) }
        check(s.summaries().size==4)
        cloud.breakReads=false; cloud.movedHistory=true
        assertIssue(GitIssue.HISTORY) { s.step(cloud) }
        check(s.summaries().size==4)
    }
}
private fun draftsAndCopy(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        val d=GitDraft(newGitId(),null,0,"独立草稿",1)
        s.saveDraft(d)
        check(s.records().isEmpty() && s.draft(d.id)==d)
        s.finishDraft(d)
        check(s.draft(d.id)==null && s.records().size==1)
        val modified=s.read(d.id)!!
        s.editTest(modified,"新稿")
        val stale=d.copy(id=newGitId(),note=d.id,version=modified.revision)
        s.saveDraft(stale)
        check(runCatching { s.finishDraft(stale) }.exceptionOrNull() is GitStaleEditor)
        check(s.draft(stale.id)==stale)
        s.finishDraft(stale,true)
        check(s.records().size==2)
        val sample=listOf(BackupRecord("one","复制版",99,"sent"))
        check(s.copyIntoLibrary(sample).added==1)
        check(s.copyIntoLibrary(sample).skipped==1)
        check(s.records().size==3)
    }
}
private fun deletion(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        s.step(cloud)
        val key=s.newTest("初始")
        s.step(cloud)
        val initial=s.read(key)!!
        s.editTest(initial,"更新")
        s.step(cloud)
        val repo=s.binding()!!
        val ver=cloud.api.versions(repo,cloud.head,initial.doc.path,1)[1]
        val old=cloud.api.version(repo,ver)!!
        check(old==initial.doc)
        s.restoreVersion(key,s.read(key)!!.revision,old)
        check(!s.step(cloud) && cloud.files[old.path]==initial.doc.raw)
        s.setRemoved(key,s.read(key)!!.revision,true)
        check(s.summaries().isEmpty() && s.summaries(trash=true).size==1)
        s.unhideOrRecover(key,s.read(key)!!.revision)
        s.setRemoved(key,s.read(key)!!.revision,false)
        cloud.advance(mapOf(old.path to old.edit("电脑改动",key,4).raw))
        s.step(cloud)
        val clash=s.read(key)!!
        check(clash.conflict?.kind==Clash.DELETE)
        s.resolve(key,clash.revision,GitChoice.LOCAL)
        s.step(cloud)
        check(old.path !in cloud.files && s.read(key)!!.gone)
        s.unhideOrRecover(key,s.read(key)!!.revision)
        s.step(cloud)
        check(s.summaries().size==1 && s.records().size==2)
    }
}
private fun simultaneousDrafts(ctx: Context) {
    withGitLibrary(ctx,FixtureGit()) { s ->
        val d=GitDraft(newGitId(),null,0,"共有原稿",2)
        s.saveDraft(d)
        val a=GitDraftWriter(d)
        val b=GitDraftWriter(d)
        val first=a.persist(s,d.copy(body="第一个窗口",updated=3))
        check(runCatching { b.discard(s) }.exceptionOrNull() is GitStaleEditor)
        val other=b.persist(s,d.copy(body="另一个窗口",updated=3))
        check(other.id!=first.id && s.drafts().size==2 && s.draft(d.id)==first)
        s.finishDraft(first)
        check(runCatching { s.finishDraft(first) }.exceptionOrNull() is GitStaleEditor)
        b.discard(s)
        check(s.drafts().isEmpty() && s.read(first.id)!!.doc.body==first.body)
        val third=GitDraftWriter(d).persist(s,d.copy(body="迟到的输入",updated=4))
        check(third.id!=first.id && s.draft(third.id)==third)
    }
}

private fun invalidDownloads(ctx: Context) {
    val cloud=FixtureGit()
    val d=GitDoc.create("有效正文",9,emptySet())
    cloud.advance(linkedMapOf("notes/a.md" to "bad\u0000raw",
        "notes/b.md" to "---\nnotes_id: bad\n---\n","notes/c.md" to "version https://git-lfs.github.com/spec/v1",
        d.path to d.raw))
    withGitLibrary(ctx,cloud) { s ->
        check(s.step(cloud))
        repeat(3) { assertIssue(GitIssue.PARTIAL) { s.step(cloud,1) } }
        check(!s.step(cloud,1) && s.records().single().doc==d && s.get("skipped")=="3")
        cloud.advance(mapOf("notes/a.md" to "从电脑修复"))
        check(!s.step(cloud,1) && s.records().size==2 && s.get("skipped")=="2")
        check(cloud.writes==1)
    }
    check(runCatching {
        readGitResponse(byteArrayOf(0xC0.toByte(),0x80.toByte()).inputStream(),1024)
    }.exceptionOrNull() is java.nio.charset.CharacterCodingException)
}

private fun markdownArchive(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        s.step(cloud)
        val key=s.newTest("旧版合成笔记")
        s.step(cloud)
        val before=s.read(key)!!
        s.editTest(before,"手机版本")
        cloud.advance(mapOf(before.doc.path to before.doc.edit("网页版",key,2).raw))
        s.step(cloud)
        val unsaved=GitDraft(newGitId(),null,0,"---\n未完成的文件头",3)
        s.saveDraft(unsaved)
        val records=GitArchive.export(ctx,s.library)
        val password=newGitId().toCharArray()
        val encrypted=BackupCodec.encrypt(records,password)
        check(!encrypted.decodeToString().contains("合成笔记"))
        check(runCatching { BackupCodec.decrypt(encrypted,newGitId().toCharArray()) }.isFailure)
        val verified=BackupCodec.decrypt(encrypted,password)
        password.fill('\u0000')
        check(verified.size==4 && verified==records)
        for (row in verified) check(!row.body.contains(s.get("credential")!!) &&
            !row.body.contains(s.get("binding")!!) && !row.body.contains(s.get("epoch")!!))
        val id=newGitId()
        try {
            val other=BackupRecord("legacy","原有小记",1,"sent")
            check(runCatching { GitArchive.preview(ctx,id,verified+other) }.isFailure)
            val wrong=verified.first().copy(body="notes/new.md\nanother")
            check(runCatching { GitArchive.preview(ctx,id,listOf(wrong)) }.isFailure)
            val preview=GitArchive.preview(ctx,id,verified)
            val original=verified.first()
            GitStore(ctx,id).use { t ->
                t.transaction { t.rescue(GitDoc(original.body.substringBefore('\n'),original.body.substringAfter('\n')),"历史版本",1) }
            }
            check(runCatching { GitArchive.restore(ctx,id,verified,preview) }.isFailure)
            val fresh=GitArchive.preview(ctx,id,verified)
            check(fresh.existing==1 && GitArchive.restore(ctx,id,verified,fresh).inserted==3)
            check(runCatching { GitArchive.restore(ctx,id,verified,preview) }.isFailure)
            check(GitArchive.preview(ctx,id,verified).additions.isEmpty())
            GitStore(ctx,id).use { target ->
                val recovered=target.recovered().map { target.rescued(it.key).body }.toSet()
                check(recovered==setOf("旧版合成笔记","手机版本","网页版",unsaved.body))
                check(target.counts()==GitCounts(0,0,0) && target.records().isEmpty() && target.frozen()==null)
                check(target.binding()==null && target.get("credential")==null)
            }
        } finally { ctx.deleteDatabase("markdown-$id.db") }
    }
}

private fun manualMerge(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        s.step(cloud)
        val key=s.newTest("底稿")
        s.step(cloud)
        val first=s.read(key)!!
        s.editTest(first,"甲")
        val remote=first.doc.edit("乙",key,1)
        cloud.advance(mapOf(remote.path to remote.raw))
        s.step(cloud)
        val clash=s.read(key)!!
        val draft=GitDraft(newGitId(),key,clash.revision,"甲和乙",3,true)
        s.saveDraft(draft)
        s.finishDraft(draft)
        check(s.draft(draft.id)==null && s.recovered().size==2)
        check(s.read(key)!!.base==remote && s.read(key)!!.pending)
        check(runCatching { s.resolve(key,clash.revision,GitChoice.REMOTE) }.exceptionOrNull() is GitStaleEditor)
        check(!s.step(cloud))
        val result=GitDoc(remote.path,cloud.files.getValue(remote.path))
        check(result.body=="甲和乙" && result.stableId==key && s.counts()==GitCounts(0,0,0))
    }
}

private fun trashCapacity(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        val doc=GitDoc("notes/已删除.md","旧".repeat(172000))
        s.transaction {
            for (i in 1..50) s.write(GitNote(newGitId(),doc,null,1,i.toLong(),deleted=true))
        }
        // One stored object and 50 tombstones must not inflate a normal sync into 25 MB.
        assertIssue(GitIssue.SIZE) { s.records() }
        check(s.records(forSync=true).isEmpty())
        val key=s.newTest("新内容")
        check(s.step(cloud) && !s.step(cloud))
        check(!s.read(key)!!.pending && s.summaries(trash=true).size==50)
        check(s.records(forSync=true).single().key==key)
    }
}

private fun largeMarkdown(ctx: Context) {
    withGitLibrary(ctx,FixtureGit()) { s ->
        val body="# 标题\n"+"大段文字".repeat(180000)+"\n最后一行"
        val key=s.newTest(body)
        check(s.read(key)!!.doc.body==body && s.summaries("最后一行").single().key==key)
        check(s.counts()==GitCounts(0,0,1) && s.summaries().single().status.startsWith("超限"))
        val records=GitArchive.export(ctx,s.library)
        check(BackupCodec.layout(records).version==2 && records.single().body.endsWith(body))
        s.editTest(s.read(key)!!,"拆分后的正文")
        check(s.counts()==GitCounts(1,0,0))
    }
}
private fun localCopy(ctx: Context) {
    val id=newGitId()
    try {
        val cloud=FixtureGit()
        withGitLibrary(ctx,cloud) { target ->
            GitStore(ctx,id).use { from ->
                from.put("local","1")
                val key=from.newTest("本机版")
                val hidden=from.newTest("隐藏版")
                from.setRemoved(hidden,1,true)
                from.saveDraft(GitDraft(newGitId(),null,0,"草稿不参加",1))
                val initial=from.localItems()
                check(initial.single().key==key)
                from.editTest(from.read(key)!!,"新版")
                check(runCatching { target.copyLocalMarkdown(id,initial) }.isFailure)
                check(target.records().isEmpty())
                val items=from.localItems()
                check(target.copyLocalMarkdown(id,items).added==1)
                check(target.copyLocalMarkdown(id,items).skipped==1)
                val copy=target.records().single()
                check(copy.doc.body=="新版" && copy.doc.stableId!=key && copy.pending)
                check(from.summaries().single().status=="仅本机" && from.drafts().size==1)
                assertIssue(GitIssue.CHANGED) { target.copyLocalMarkdown(target.library,items) }
                check(cloud.writes==0)
            }
        }
    } finally { ctx.deleteDatabase("markdown-$id.db") }
}

private fun initialRace(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        val local=s.newTest("首次拉取前的草稿已保存")
        val other=newGitId()
        cloud.advance(mapOf(GIT_MARKER to markerFor(other)))
        assertIssue(GitIssue.CHANGED) { s.step(cloud) }
        check(cloud.writes==0 && s.read(local)!!.pending)
        val epoch=s.get("epoch")!!
        s.install(cloud.api.preview("notes-vault"),GitGrant.personal(newGitId()))
        assertIssue(GitIssue.PAUSED) { s.guard(epoch) }
        check(!s.step(cloud) && s.get("vault")==other && cloud.writes==1)
        cloud.advance(mapOf(GIT_MARKER to markerFor(newGitId())))
        assertIssue(GitIssue.CHANGED) { s.step(cloud) }
        assertIssue(GitIssue.CHANGED) {
            s.install(cloud.api.preview("notes-vault"),GitGrant.personal(newGitId()))
        }
        check(cloud.writes==1 && s.get("vault")==other)
    }
}

private fun debounce(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        check(!s.recentlyChecked())
        check(s.step(cloud) && !s.recentlyChecked())
        check(!s.step(cloud))
        val time=s.get("checked")!!.toLong()
        check(s.recentlyChecked(time) && !s.recentlyChecked(time-1) && !s.recentlyChecked(time+60_000))
        s.newTest("不可漏发的更改")
        check(!s.recentlyChecked(time+50))
    }
}
private fun markdownBytes(ctx: Context) {
    val cloud=FixtureGit()
    val id=newGitId()
    val header="\uFEFF---\r\nnotes_id: \"$id\"\r\n# 注释\r\ntags: [中文, 📖]\r\n---\r\n"
    val raw=header+"# 中文标题\r\n\r\n[链接](../书单.md)\r\n"
    val name="notes/电脑/原路径.md"
    val moved="notes/电脑/新路径.md"
    cloud.advance(mapOf(name to raw,"notes/empty.md" to ""))
    withGitLibrary(ctx,cloud) { s ->
        check(s.step(cloud) && !s.step(cloud))
        check(s.text(gitHash(raw))==raw && s.text(gitHash(""))=="")
        val row=s.records().single { it.doc.stableId==id }
        check(row.doc.raw==raw && s.summaries("书单").size==1)
        val draft=GitDraft(newGitId(),null,0,"\uFEFF\r\n原文",1)
        s.saveDraft(draft)
        check(s.draft(draft.id)==draft)
        s.editTest(row,row.doc.body.replace("\r\n","\n")+"追加一行\n")
        cloud.advance(mapOf(name to null,moved to raw))
        check(!s.step(cloud))
        val expected=raw+"追加一行\r\n"
        check(cloud.files[moved]==expected && name !in cloud.files)
        check(s.read(row.key)!!.base?.raw==expected)
        val records=GitArchive.export(ctx,s.library)
        check(records.any { it.body=="$moved\n$expected" })
        s.db.execSQL("UPDATE bodies SET raw=X'00' WHERE oid=?",arrayOf(gitHash(expected)))
        assertIssue(GitIssue.STORAGE) { s.read(row.key) }
    }
}
private fun stagedIndex(ctx: Context) {
    val cloud=FixtureGit()
    val docs=(1..100).map { GitDoc.create("# 第 $it 篇",1,emptySet()) }
    cloud.advance(docs.associate { it.path to it.raw }+mapOf(GIT_MARKER to markerFor(newGitId())))
    withGitLibrary(ctx,cloud) { s ->
        assertIssue(GitIssue.PARTIAL) { s.step(cloud,11) }
        val before=cloud.treeReads
        val vault=s.get("vault")!!
        check(s.staged(cloud.head,vault)!!.blobs.size==100)
        check(s.staged(cloud.head,newGitId())==null && s.get("progress")=="11 / 100")
        GitStore(ctx,s.library).use { next ->
            assertIssue(GitIssue.PARTIAL) { next.step(cloud,11) }
            check(next.get("progress")=="22 / 100" && cloud.treeReads==before)
            next.put("scan:part:0","[]")
            check(next.staged(cloud.head,vault)==null)
            assertIssue(GitIssue.PARTIAL) { next.step(cloud,11) }
            check(cloud.treeReads>before && next.get("progress")=="33 / 100")
            val old=cloud.head
            cloud.advance(mapOf(docs.first().path to null, "notes/new.md" to "新文件"))
            check(next.staged(cloud.head,vault)==null && next.staged(old,vault)!=null)
            assertIssue(GitIssue.PARTIAL) { next.step(cloud,11) }
            check(next.records().isEmpty() && next.get("progress")=="43 / 100")
            check(!next.step(cloud,200))
            check(next.get("scan:head")==null && next.get("progress")==null && next.records().size==100)
            check(next.records().none { it.doc.path==docs.first().path })
            check(next.summaries("新文件").size==1 && !next.step(cloud) && cloud.writes==0)
        }
    }
}
private fun archiveVolumes(ctx: Context) {
    withGitLibrary(ctx,FixtureGit()) { s ->
        val large="甲乙丙丁".repeat(76000)
        val ids=(1..10).map { s.newTest("# 第 $it 篇\n$large") }
        val parts=GitArchive.parts(ctx,s.library)
        check(parts.size==2 && parts.all { it.bytes<=8L*GIT_FILE_LIMIT })
        check(runCatching { GitArchive.export(ctx,s.library) }.exceptionOrNull() is ArchiveProblem)
        val imported=newGitId()
        val pass=newGitId().toCharArray()
        try {
            var count=0
            for (part in parts.reversed()) {
                val records=GitArchive.export(ctx,s.library,part)
                val bytes=BackupCodec.encrypt(records,pass)
                val decoded=BackupCodec.decrypt(bytes,pass)
                bytes.fill(0)
                val preview=GitArchive.preview(ctx,imported,decoded)
                count+=GitArchive.restore(ctx,imported,decoded,preview).inserted
            }
            check(count==10)
            GitStore(ctx,imported).use { t ->
                check(t.records().isEmpty() && t.recovered().map { t.rescued(it.key).stableId }.toSet()==ids.toSet())
            }
            s.editTest(s.read(ids.first())!!,"新版")
            check(runCatching { GitArchive.export(ctx,s.library,parts.first()) }.exceptionOrNull() is ArchiveProblem)
        } finally { pass.fill('\u0000'); ctx.deleteDatabase("markdown-$imported.db") }
    }
}
