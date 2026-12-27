package com.weepwood.yuquecapture

import java.io.InputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Original state is for preview only. Never use it to schedule uploads. */
internal data class BackupRecord(val id: String, val body: String, val created: Long, val state: String) {
    val hidden get() = state == "discarded" || state == "remote_deleted" || state == "remote_missing"
    val localState get() = if (hidden) "discarded" else "restored"
    override fun toString() = "BackupRecord(redacted)"
}

/** Authenticated magic/version/salt/nonce, encrypted rows, 128-bit tag. Big endian.
 * v2 only extends the per-row limit. Older readers reject it before attempting import.
 * Call off the UI thread. Caller owns the stream and clears the password after use.
 */
internal object BackupCodec {
    private const val MAGIC = 0x5951424B // YQBK
    private const val V1 = 1
    private const val V2 = 2
    private const val HEADER = 8 + 16 + 12
    private const val TAG = 16
    private const val MAX_PLAIN = 8 * 1024 * 1024
    private const val MAX_FILE = HEADER + MAX_PLAIN + TAG
    private const val V1_READ_BODY = 2 * 1024 * 1024
    private const val V1_WRITE_BODY = 1536 * 1024 // compatible with the original local restore path
    private const val MAX_ID = 256
    const val MAX_ROWS = 10000
    const val MIN_PASSWORD = 8
    const val MAX_PASSWORD = 1024
    private val states = setOf("pending", "sending", "sent", "blocked", "uncertain",
        "remote_deleted", "remote_missing", "discarded", "restored", "draft", "queued")

    fun read(input: InputStream): ByteArray {
        // A provider can stream in tiny chunks and may not know the file size. Grow only
        // when needed, cap memory, and still probe one byte beyond an exact-size file.
        var buffer = ByteArray(8192)
        var size = 0
        try {
            while (size < MAX_FILE) {
                if (size == buffer.size) {
                    val old = buffer
                    buffer = old.copyOf(if (old.size >= MAX_PLAIN / 2) MAX_FILE else old.size * 2)
                    old.fill(0)
                }
                val n = input.read(buffer, size, buffer.size - size)
                if (n < 0) break
                require(n in 1..buffer.size - size)
                size += n
            }
            require(size >= HEADER + TAG + 4)
            if (size == MAX_FILE) require(input.read() == -1)
            return buffer.copyOf(size)
        } finally {
            buffer.fill(0)
        }
    }

    fun checkLimits(count: Long, bytes: Long, largestBody: Long) {
        if (largestBody > MAX_PLAIN) throw ArchiveProblem("单条正文超过 8 MiB（UTF-8），无法完整备份或恢复。")
        if (count > MAX_ROWS || bytes > MAX_PLAIN) throw ArchiveProblem(
            "包含隐藏记录、草稿与元数据后超过备份上限（10,000 条或 8 MiB），操作已取消。")
    }

    class Layout(val size: Int, val version: Int)

    fun encodedSize(records: List<BackupRecord>) = layout(records).size

    /** Account for the UTF-8 ID, every header, and the state after restoring a copy. */
    fun layout(records: List<BackupRecord>): Layout {
        var size = 4L
        var afterRestore = 4L
        var version = V1
        checkLimits(records.size.toLong(), size, 0)
        val ids = HashSet<String>()
        for (row in records) {
            checkLimits(0, 0, row.body.length.toLong())
            validate(row, ids)
            val idBytes = utf8Size(row.id)
            require(idBytes <= MAX_ID)
            val bodyBytes = utf8Size(row.body)
            if (bodyBytes > V1_WRITE_BODY) version = V2
            // timestamp + three length prefixes; all allowed states are ASCII.
            val fixed = 8L + 12L + idBytes + bodyBytes
            size += fixed + row.state.length
            afterRestore += fixed + row.localState.length
            // A new file must also fit after an empty-device restore changes state lengths.
            checkLimits(0, maxOf(size, afterRestore), bodyBytes.toLong())
        }
        return Layout(size.toInt(),version)
    }

    private fun utf8Size(value: String): Int {
        val bytes = value.encodeToByteArray(throwOnInvalidSequence = true)
        return try { bytes.size } finally { bytes.fill(0) }
    }

    fun encrypt(records: List<BackupRecord>, password: CharArray): ByteArray {
        val format = layout(records)
        val header = ByteArray(HEADER).also { SecureRandom().nextBytes(it) }
        ByteBuffer.wrap(header).putInt(MAGIC).putInt(format.version)
        val plain = ByteBuffer.allocate(format.size)
        try {
            plain.putInt(records.size)
            for (row in records) {
                plain.putLong(row.created)
                plain.writeString(row.state, 32)
                plain.writeString(row.id, MAX_ID)
                plain.writeString(row.body, if (format.version == V1) V1_WRITE_BODY else MAX_PLAIN)
            }
            val result = ByteArray(HEADER + plain.position() + TAG)
            header.copyInto(result)
            val size = cipher(header, password, Cipher.ENCRYPT_MODE)
                .doFinal(plain.array(), 0, plain.position(), result, HEADER)
            check(size == result.size - HEADER)
            return result
        } finally {
            plain.array().fill(0)
        }
    }

    fun decrypt(bytes: ByteArray, password: CharArray): List<BackupRecord> {
        require(bytes.size in HEADER + TAG + 4..MAX_FILE)
        val header = bytes.copyOf(HEADER)
        val prefix = ByteBuffer.wrap(header)
        require(prefix.int == MAGIC)
        val bodyLimit = when (prefix.int) {
            V1 -> V1_READ_BODY
            V2 -> MAX_PLAIN
            else -> throw ArchiveProblem("不支持此备份版本，请检查文件或更新应用。")
        }
        // Authenticate the complete archive before parsing even the record count.
        val plain = cipher(header, password, Cipher.DECRYPT_MODE).doFinal(bytes, HEADER, bytes.size - HEADER)
        try {
            val src = ByteBuffer.wrap(plain)
            val count = src.int
            require(count in 0..MAX_ROWS)
            val ids = HashSet<String>()
            val rows = List(count) {
                val created = src.long
                val state = src.readString(32)
                BackupRecord(src.readString(MAX_ID), src.readString(bodyLimit), created, state)
                    .also { validate(it, ids) }
            }
            require(!src.hasRemaining())
            return rows
        } finally {
            plain.fill(0)
        }
    }

    private fun validate(row: BackupRecord, ids: MutableSet<String>) {
        require(row.created >= 0 && row.state in states)
        require(row.id.length in 1..MAX_ID && row.id.isNotBlank() && row.id.none { it.isISOControl() })
        require(ids.add(row.id) && row.body.length in 1..MAX_PLAIN && row.body.isNotBlank())
    }

    private fun ByteBuffer.writeString(value: String, limit: Int) {
        val data = value.encodeToByteArray(throwOnInvalidSequence = true)
        try {
            require(data.size <= limit && remaining() >= data.size + 4)
            putInt(data.size)
            put(data)
        } finally {
            data.fill(0)
        }
    }

    private fun ByteBuffer.readString(limit: Int): String {
        val size = int
        require(size in 1..limit && size <= remaining())
        val start = position()
        position(start + size)
        return array().decodeToString(start, start + size, throwOnInvalidSequence = true)
    }

    private fun cipher(header: ByteArray, password: CharArray, mode: Int): Cipher {
        require(password.size in MIN_PASSWORD..MAX_PASSWORD && password.any { !it.isWhitespace() })
        val spec = PBEKeySpec(password, header.copyOfRange(8, 24), 600_000, 256)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, header.copyOfRange(24, HEADER)))
                updateAAD(header)
            }
        } finally {
            key.fill(0)
        }
    }
}

/** Immutable draft observation for validating a database snapshot. */
internal data class ArchiveDraft(val version: Long, val state: DraftState) {
    override fun toString() = "ArchiveDraft(redacted)"
}

internal class ArchiveProblem(message: String) : IllegalArgumentException(message)

internal object ArchivePlan {
    class Source(val notes: List<BackupRecord>, val draft: DraftState)
    data class Merge(val additions: List<BackupRecord>, val existing: Int, val conflictsKept: Int)

    // A save moves a draft from preferences to SQLite. Don't combine the old
    // database with a later journal, or hold the UI's journal lock during SQL.
    fun readStable(capture: () -> ArchiveDraft, readNotes: () -> List<BackupRecord>,
                   current: (Long) -> Boolean): Source {
        repeat(3) {
            val draft = capture()
            val notes = readNotes()
            if (current(draft.version)) return Source(notes, draft.state)
        }
        throw ArchiveProblem("草稿正在变动，请稍后重试。")
    }

    fun compose(notes: List<BackupRecord>, draft: DraftState?): List<BackupRecord> {
        val index = notes.associateByTo(linkedMapOf()) { it.id }
        require(index.size == notes.size)
        fun include(row: BackupRecord) {
            // A removed copy stays hidden, but must not swallow the live draft.
            // Reuse earlier conflict IDs so another export does not fork the same text.
            var id = row.id
            repeat(index.size + 1) {
                val previous = index[id]
                if (previous == null) {
                    index[id] = row.copy(id = id)
                    return
                }
                if (previous.body == row.body && !previous.hidden) {
                    if (previous.state == "restored") index[id] = previous.copy(state = row.state)
                    return
                }
                id = conflictId(id, row.body)
            }
            throw ArchiveProblem("草稿标识冲突，无法完整备份。")
        }
        if (draft != null) {
            if (draft.body.isNotBlank() && index[draft.id]?.body != draft.body) {
                include(BackupRecord("draft:" + draft.id, draft.body, 0, "draft"))
            }
            if (draft.queued.isNotBlank()) include(BackupRecord("queued:" + draft.id, draft.queued, 0, "queued"))
        }
        val records = index.values.toList()
        BackupCodec.encodedSize(records)
        return records
    }

    fun merge(notes: List<BackupRecord>, draft: DraftState?, incoming: List<BackupRecord>): Merge {
        BackupCodec.encodedSize(incoming)
        val index = notes.associateByTo(linkedMapOf()) { it.id }
        val additions = mutableListOf<BackupRecord>()
        var conflicts = 0
        for (record in incoming) {
            val id = targetId(index, record, draft?.id) ?: continue
            val saved = record.copy(id = id, state = record.localState)
            index[id] = saved
            additions += saved
            if (id != record.id) conflicts++
        }
        // Capacity applies to a future *full* export, not just the file being imported.
        compose(index.values.toList(), draft)
        return Merge(additions, incoming.size - additions.size, conflicts)
    }

    private fun conflictId(id: String, body: String): String {
        val bytes = ("notes-backup-conflict\u0000" + id + "\u0000" + body).toByteArray(Charsets.UTF_8)
        return try { UUID.nameUUIDFromBytes(bytes).toString() } finally { bytes.fill(0) }
    }

    /** Same text at a known ID is a replay. Keep the v1 deterministic conflict ID. */
    private fun targetId(index: Map<String, BackupRecord>, row: BackupRecord, reserved: String? = null): String? {
        val original = index[row.id]
        if (original?.body == row.body) return null
        // A previous restore may have avoided a live draft's UUID. Once that draft is
        // gone the UUID can be free again, but the deterministic copy is still a replay.
        val alternate = conflictId(row.id, row.body)
        val conflict = index[alternate]
        if (conflict?.body == row.body) return null
        if (original == null && row.id != reserved) return row.id
        check(conflict == null && alternate != reserved) { "Backup identity collision" }
        return alternate
    }
}
