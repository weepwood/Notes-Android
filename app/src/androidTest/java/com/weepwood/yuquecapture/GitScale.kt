package com.weepwood.yuquecapture

import android.content.Context
import android.os.Debug
import android.os.SystemClock

/** Opt-in performance/continuation fixture. All Git objects and responses are local. */
internal fun gitScale(ctx: Context, status: (String) -> Unit) {
    val now=SystemClock::elapsedRealtime
    for (count in listOf(100,1000,10000)) {
        val cloud=FixtureGit()
        val sample=buildMap {
            put(GIT_MARKER,markerFor(newGitId()))
            for (i in 1..count) {
                val doc=GitDoc.create("# 合成笔记 $i\n\n- [ ] 核对索引 $i。\n",1000,emptySet())
                put(doc.path,doc.raw)
            }
        }
        cloud.advance(sample)
        withGitLibrary(ctx,cloud) { s ->
            var passes=0
            val started=now()
            val trees=cloud.treeReads
            val reads=cloud.reads
            val blobs=cloud.blobReads
            var highest=0
            var mostPss=0L
            do {
                passes++
                val incomplete=try {
                    check(!s.step(cloud))
                    false
                } catch (e: GitFailure) {
                    check(e.issue==GitIssue.PARTIAL)
                    true
                }
                check(passes <= (count+47)/48)
                if (passes%10==0 || !incomplete || passes==1) {
                    val runtime=Runtime.getRuntime()
                    highest=maxOf(highest,((runtime.totalMemory()-runtime.freeMemory())/1024).toInt())
                    mostPss=maxOf(mostPss,Debug.getPss())
                }
                if (passes%50==0) status("SCALE $count pass=$passes")
            } while (incomplete)
            val elapsed=now()-started
            val requests=cloud.reads-reads
            check(cloud.treeReads-trees==3 && cloud.blobReads-blobs==count+1)
            check(passes==(count+47)/48)
            check(s.summaries().size==count && s.summaries("索引 $count。").size==1)
            val before=cloud.reads
            val refreshStart=now()
            repeat(3) { check(!s.step(cloud)) }
            val refresh=now()-refreshStart
            check(cloud.writes==0 && cloud.reads-before==9)
            val saved=now()
            val id=s.newTest("本机离线输入")
            val save=now()-saved
            check(s.read(id)!!.pending)
            if (count==GIT_INDEX_LIMIT) {
                assertIssue(GitIssue.SIZE) { s.step(cloud) }
                check(s.read(id)!!.pending && s.frozen()==null && cloud.writes==0)
            }
            status("PASS scale-$count parts=$passes trees=3 reads=$requests writes=0 ms=$elapsed " +
                "clean3ms=$refresh saveMs=$save heapSampleKiB=$highest pssSampleKiB=$mostPss")
        }
    }
}
