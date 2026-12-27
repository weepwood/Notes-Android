package com.weepwood.yuquecapture

import android.content.Context

/** Fixed OpenJDK 21 v1 export. Authenticated Android imports must retain Unicode exactly. */
internal fun archiveInteroperability(ctx: Context) {
    val fixture = android.util.Base64.decode(
        "WVFCSwAAAAGt/MnU7bP1Oyu+4GJhMx1r0wjWAdvcXsisozfoUvqasfsptfOQEDtBsxMa1Iy76uJibbk3Bpk5bmQk0LK+A9Qy6yGqko8yOadOq1UVUQ8HKE3Msnff7rbR5C8Ql2npU/Y3Nj0Wxg7aPmO+2Gfq2IoLb/Nik/dvprc6xfbpIu3hWN2DhQL95YtImetajkub0jFwTGsdZFO2dDncyRFxb+UtizskT56EOVrreQ==", android.util.Base64.NO_WRAP)
    val pass = "示例口令🔐8942".toCharArray()
    val expected = listOf(BackupRecord("interop-v1","一份测试小记 🌙\n下一行",8123,"uncertain"),
        BackupRecord("hidden-v1","本地移除",17,"discarded"))
    val invalid = fixture.copyOf()
    invalid[invalid.lastIndex] = (invalid.last().toInt() xor 1).toByte()
    check(runCatching { BackupCodec.decrypt(fixture,"wrong-pass".toCharArray()) }.isFailure)
    check(runCatching { BackupCodec.decrypt(invalid,pass) }.isFailure)
    check(LocalArchiveRepository.snapshot(ctx).isEmpty())
    val records = BackupCodec.decrypt(BackupCodec.read(fixture.inputStream()),pass)
    check(records == expected)
    val plan = LocalArchiveRepository.preview(ctx,records)
    check(plan.additions.map { it.state } == listOf("restored","discarded"))
    check(LocalArchiveRepository.restore(ctx,records,plan).inserted == 2)
    check(LocalArchiveRepository.restore(ctx,records).existing == 2)
    Store(ctx).use { check(!it.hasPending() && it.list().single().body == expected.first().body) }
    val snapshot = LocalArchiveRepository.snapshot(ctx)
    val encrypted = BackupCodec.encrypt(snapshot,pass)
    check(BackupCodec.decrypt(encrypted,pass) == snapshot)
    pass.fill('\u0000')
    encrypted.fill(0)
}

/** Only called after ReliabilityRunner has reset its isolated debug fixture. */
internal fun archiveRoundTrip(ctx: Context) {
    check(ctx.packageName == "com.weepwood.yuquecapture.debug")
    val id = DraftJournal.read(ctx).id
    DraftJournal.update(ctx, id, "unsaved")
    DraftJournal.share(ctx, "incoming", true)
    val records = LocalArchiveRepository.snapshot(ctx)
    check(records.map { it.state }.toSet() == setOf("draft", "queued"))
    val preview = LocalArchiveRepository.preview(ctx, records)
    Store(ctx).use { check(it.list().isEmpty()) }
    check(LocalArchiveRepository.restore(ctx, records, preview).inserted == 2)
    val second = LocalArchiveRepository.snapshot(ctx)
    check(second.size == 2 && second.map { it.id }.toSet() == setOf("draft:$id", "queued:$id"))
    check(LocalArchiveRepository.restore(ctx, second).inserted == 0)
    DraftJournal.update(ctx, id, "edited draft")
    val changed = LocalArchiveRepository.snapshot(ctx)
    check(changed.size == 3 && changed.map { it.id }.distinct().size == 3)
    check(LocalArchiveRepository.restore(ctx, changed).inserted == 1)
    check(LocalArchiveRepository.snapshot(ctx).size == 3)
    check(DraftJournal.read(ctx).body == "edited draft" && DraftJournal.read(ctx).queued == "incoming")
    val fresh = listOf(BackupRecord("new", "preview", 4, "uncertain"))
    val stale = LocalArchiveRepository.preview(ctx, fresh)
    LocalArchiveRepository.restore(ctx, listOf(fresh.single().copy(body = "other")))
    check(runCatching { LocalArchiveRepository.restore(ctx, fresh, stale) }.isFailure)
    Store(ctx).use {
        check(it.find("new")?.body == "other" && !it.hasPending())
        check(it.list().none { item -> item.body == "preview" })
    }
}

internal fun archiveCapacity(ctx: Context) {
    check(ctx.packageName == "com.weepwood.yuquecapture.debug")
    val body = "界".repeat(524288) // 1.5 MiB in UTF-8
    val valid = BackupRecord("near-limit", body, 1, "sending")
    check(LocalArchiveRepository.restore(ctx, listOf(valid)).inserted == 1)
    check(LocalArchiveRepository.snapshot(ctx).single().body == body)
    check(BackupCodec.layout(listOf(valid)).version == 1)
    val large = valid.copy(id = "large",body = "字".repeat(800_000) + "🌕 终点")
    val password = "测试长篇备份 987".toCharArray()
    val bytes = BackupCodec.encrypt(listOf(large),password)
    check(java.nio.ByteBuffer.wrap(bytes).getInt(4) == 2)
    val incoming = BackupCodec.decrypt(BackupCodec.read(bytes.inputStream()),password)
    check(incoming.single() == large)
    check(LocalArchiveRepository.restore(ctx,incoming).inserted == 1)
    check(LocalArchiveRepository.restore(ctx,incoming).existing == 1)
    val result = LocalArchiveRepository.snapshot(ctx)
    check(result.single { it.id == "large" }.body == large.body && BackupCodec.layout(result).version == 2)
    val bad = listOf(BackupRecord("first", "must roll back", 0, "draft"),
        valid.copy(id = "too-large", body = body.repeat(3)))
    check(runCatching { LocalArchiveRepository.restore(ctx, bad) }.isFailure)
    Store(ctx).use {
        check(!it.hasPending() && it.find("first") == null && it.find("too-large") == null)
        check(it.find("near-limit")?.body == body && it.find("large")?.body == large.body)
        check(it.list().size == 2)
    }
}
