package com.weepwood.yuquecapture

import android.content.Context
import android.content.Intent
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteException
import android.net.Uri

internal fun appLinkBoundary() {
    val token="s".repeat(43)
    val domain=BuildConfig.NOTES_AUTH_HOST
    val address="https://$domain/android/complete?ticket=$token"
    fun parse(url: String, action: String=Intent.ACTION_VIEW)=Intent(action,Uri.parse(url)).loginTicket()
    check(parse(address)==token && parse(address,Intent.ACTION_SEND)==null)
    for (wrong in listOf(address.replace("https:","http:"),address.replace(domain,"$domain.example.org"),
        address.replace(domain,"$domain:443"),address.replace(domain,"name@$domain"),address+"#fragment",
        address+"&ticket=$token",address+"&repository=other",address.dropLast(1),
        address.replace("android/complete","android%2Fcomplete"),address.replace("ticket=","token="))) {
        check(parse(wrong)==null)
    }
}

internal fun interruptedRefresh(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        val original=GitGrant(newGitId(),newGitId(),1,99999)
        s.install(cloud.api.preview(),original)
        val epoch=s.get("epoch")!!
        val id=s.newTest("未上传的本机修改")
        val oauth=GitOAuth(GitTransport { _,_ ->
            GitStore(ctx,s.library).use { second -> second.pause(disconnect=true) }
            GitResponse(200,obj("access_token" to newGitId(),"refresh_token" to newGitId(),
                "expires_in" to 1800,"refresh_token_expires_in" to 10000).toString())
        },{10L})
        assertIssue(GitIssue.PAUSED) { s.authorize(epoch,oauth,clock={10L}) }
        check(s.get("credential")==null && s.get("issuer")==null && s.read(id)!!.pending)
        s.install(cloud.api.preview(),GitGrant(newGitId(),newGitId(),Long.MAX_VALUE,Long.MAX_VALUE))
        assertIssue(GitIssue.PAUSED) { s.authorize(epoch,oauth,clock={10L}) }
        check(s.authorize(s.get("epoch")!!).access!=original.access && cloud.writes==0)
    }
}

internal fun refusedOperations(ctx: Context) {
    val cloud=FixtureGit()
    fun proxy(onRead: (String)->GitResponse?)=GitRepository(GitTransport { path,post ->
        onRead(path) ?: cloud.request(path,post)
    })
    assertIssue(GitIssue.BRANCH) {
        proxy { if ("/git/ref/" in it) GitResponse(409,"") else null }.preview()
    }
    assertIssue(GitIssue.CONSENT) {
        proxy { path ->
            if (!path.startsWith("/user/installations?")) null else {
                val data=cloud.request(path,null).json()
                data.getJSONArray("installations").getJSONObject(0).getJSONObject("permissions").put("contents","read")
                GitResponse(200,data.toString())
            }
        }.preview()
    }
    val initial=GitDoc.create("旧版",3,emptySet())
    cloud.advance(mapOf(GIT_MARKER to markerFor(newGitId()),initial.path to initial.raw))
    withGitLibrary(ctx,cloud) { s ->
        val epoch=s.get("epoch")!!
        check(!s.step(cloud))
        val old=s.records().single()
        s.editTest(old,"留在本机")
        val prior=s.read(old.key)!!
        val before=s.get("head")
        fun refuse(api: GitRepository, issue: GitIssue) {
            assertIssue(issue) { GitSync(s,api,epoch).run() }
            check(s.read(old.key)==prior && s.get("head")==before && s.frozen()==null && cloud.writes==0)
        }
        refuse(proxy { if (it=="/user") GitResponse(401,"") else null },GitIssue.LOGIN)
        refuse(proxy { if (it==cloud.root) GitResponse(404,"") else null },GitIssue.PERMISSION)
        refuse(proxy { if (it=="/graphql") GitResponse(403,"branch protected") else null },GitIssue.PERMISSION)
        refuse(proxy { if (it=="/graphql") GitResponse(429,"",12345) else null },GitIssue.THROTTLE)
        var metadata=0
        refuse(proxy { path ->
            if (path==cloud.root && ++metadata==2) GitResponse(200,cloud.request(path,null).json()
                .put("private",false).put("visibility","public").toString()) else null
        },GitIssue.PRIVATE)
        check(metadata==2)
        val different=proxy { path -> if (path==cloud.root) GitResponse(200,cloud.request(path,null).json()
            .put("id",9999).toString()) else null }
        refuse(different,GitIssue.CHANGED)
        cloud.advance(mapOf(GIT_MARKER to markerFor(newGitId())))
        refuse(cloud.api,GitIssue.CHANGED)
    }
}

internal fun missingRoot(ctx: Context) {
    val cloud=FixtureGit()
    val sample=GitDoc.create("谨慎核对",7,emptySet())
    cloud.advance(mapOf(GIT_MARKER to markerFor(newGitId()),sample.path to sample.raw))
    withGitLibrary(ctx,cloud) { s ->
        check(!s.step(cloud))
        val original=s.records().single()
        cloud.advance(mapOf(sample.path to null))
        check(!s.step(cloud))
        val review=checkNotNull(s.read(original.key))
        check(review.conflict?.kind==Clash.MISSING && !review.deleted && review.doc==sample)
        check(!s.step(cloud) && cloud.writes==0)
        cloud.advance(mapOf(sample.path to sample.raw))
        check(!s.step(cloud) && s.read(original.key)!!.conflict==null && cloud.writes==0)
    }
}

/** Exercise SQLITE_FULL on the isolated fixture file without consuming device storage. */
internal fun storageQuota(ctx: Context) {
    val cloud=FixtureGit()
    withGitLibrary(ctx,cloud) { s ->
        val key=s.newTest("已保存的内容")
        val draft=GitDraft(newGitId(),key,1,"之前的草稿",2)
        s.saveDraft(draft)
        val pages=DatabaseUtils.longForQuery(s.db,"PRAGMA page_count",null)
        val prior=DatabaseUtils.longForQuery(s.db,"PRAGMA max_page_count",null)
        check(DatabaseUtils.longForQuery(s.db,"PRAGMA max_page_count=$pages",null)==pages)
        try {
            val error=runCatching { s.saveDraft(draft.copy(body="大".repeat(200000),updated=3),draft) }.exceptionOrNull()
            check(error is SQLiteException && error.gitFailure().issue==GitIssue.STORAGE)
        } finally {
            DatabaseUtils.longForQuery(s.db,"PRAGMA max_page_count=$prior",null)
        }
        GitStore(ctx,s.library).use { opened ->
            check(opened.read(key)!!.doc.body=="已保存的内容" && opened.draft(draft.id)==draft)
            check(opened.frozen()==null && cloud.writes==0)
            check(DatabaseUtils.stringForQuery(opened.db,"PRAGMA quick_check",null)=="ok")
            opened.saveDraft(draft.copy(body="空间恢复后",updated=5),draft)
        }
    }
}

/** The API accepted the mutation but persisting its SHA failed. Never send it again. */
internal fun receiptWriteFailure(ctx: Context) {
    val cloud=FixtureGit()
    cloud.advance(mapOf(GIT_MARKER to markerFor(newGitId())))
    withGitLibrary(ctx,cloud) { s ->
        val id=s.newTest("服务端已写入")
        s.db.execSQL("""CREATE TEMP TRIGGER reject_receipt BEFORE INSERT ON meta WHEN NEW.k='receipt'
            BEGIN SELECT RAISE(ABORT,'test rollback'); END""")
        val error=runCatching { s.step(cloud) }.exceptionOrNull()
        check(error is SQLiteException && cloud.writes==1)
        check(s.read(id)!!.pending && s.frozen()!!.receipt==null)
        GitStore(ctx,s.library).use { reopened ->
            check(!reopened.step(cloud) && !reopened.step(cloud))
            check(cloud.writes==1 && reopened.frozen()==null && !reopened.read(id)!!.pending)
        }
    }
}
