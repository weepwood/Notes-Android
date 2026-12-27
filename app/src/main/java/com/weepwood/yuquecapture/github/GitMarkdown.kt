package com.weepwood.yuquecapture

import java.nio.charset.StandardCharsets.UTF_8
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

internal const val GIT_FILE_LIMIT = 1024 * 1024
internal const val GIT_INDEX_LIMIT = 10000
internal const val GIT_MARKER = ".notes/vault.json"
internal const val GIT_ROOT = "notes/"
internal val gitUuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
internal fun newGitId() = UUID.randomUUID().toString()
internal fun gitBytes(text: String) = text.encodeToByteArray(throwOnInvalidSequence = true)
internal fun gitPathKey(path: String) = Normalizer.normalize(path, Normalizer.Form.NFC).lowercase(Locale.ROOT)

private val forbidden = Regex("""[\\/:*?"<>|\p{Cc}\p{Cf}]""")
private val reserved = Regex("(?i)(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\\..*)?")
internal fun safeSegment(part: String): Boolean =
    part.isNotBlank() && part.length <= 160 && !part.startsWith('.') &&
        part.trim() == part && !part.endsWith('.') && !forbidden.containsMatchIn(part) &&
        !reserved.matches(part) && gitBytes(part).size <= 240

internal fun validGitPath(path: String) = path.startsWith(GIT_ROOT) &&
    path.endsWith(".md", true) && path.length <= 800 && path.split('/').all(::safeSegment)

internal class GitFormatError : Exception("无法安全读取 Markdown 文件头")

/** Keep the original UTF-8 text intact. We never deserialize or serialize arbitrary YAML. */
internal data class GitDoc(val path: String, val raw: String) {
    init {
        require(validGitPath(path))
        if ('\u0000' in raw || raw.removePrefix("\uFEFF").startsWith("version https://git-lfs.github.com/spec/"))
            throw GitFormatError()
    }
    val front by lazy(LazyThreadSafetyMode.PUBLICATION) { parseFront(raw) }
    val stableId get() = front.id
    val body get() = raw.substring(front.offset)
    val title get() = body.lineSequence().map { it.trim().removePrefix("# ").trim() }
        .firstOrNull(String::isNotEmpty)?.take(100) ?: path.substringAfterLast('/')
    val size get() = gitBytes(raw).size
    override fun toString() = "GitDoc(redacted)"

    fun edit(text: String, assignedId: String, created: Long): GitDoc {
        require(gitUuid.matches(assignedId))
        val newline = if (raw.contains("\r\n")) "\r\n" else "\n"
        val plain = text.replace("\r\n", "\n")
        val bodyBytes = if (plain == body.replace("\r\n", "\n")) body
            else plain.replace("\n", newline)
        val bom = if (raw.startsWith('\uFEFF')) "\uFEFF" else ""
        val header = if (stableId != null) raw.substring(0,front.offset)
            else if (front.offset > bom.length) {
                val insert = raw.indexOf('\n') + 1
                raw.substring(0,insert) + "notes_id: \"$assignedId\"" + newline + raw.substring(insert,front.offset)
            } else bom + newHeader(assignedId,created,newline)
        val gap = if (header.isNotEmpty() && !header.endsWith('\n') && bodyBytes.isNotEmpty()) newline else ""
        return GitDoc(path, header + gap + bodyBytes).also { check(it.stableId != null) }
    }

    fun duplicate(id: String, created: Long, occupied: Set<String>, text: String = body): GitDoc {
        val revised = if (stableId == null) edit(text,id,created) else {
            val edited = edit(text,id,created)
            GitDoc(path, edited.raw.replaceRange(checkNotNull(front.idRange),id))
        }
        return revised.copy(path = freePath(text,created,id,occupied)).also { check(it.stableId == id) }
    }

    companion object {
        private val idLine = Regex("""^notes_id[ \t]*:[ \t]*(["']?)([0-9a-fA-F-]{36})\1[ \t]*(?:#.*)?$""")
        private fun parseFront(raw: String): Front {
            val start = if (raw.startsWith('\uFEFF')) 1 else 0
            if (!raw.startsWith("---",start)) return Front(start,null,null)
            val first = raw.indexOf('\n',start)
            if (first == -1 || raw.substring(start,first).trimEnd() != "---") return Front(start,null,null)
            var cursor = first + 1
            var id: String? = null
            var range: IntRange? = null
            while (cursor < raw.length && cursor < 65536) {
                val end = raw.indexOf('\n',cursor).takeIf { it >= 0 } ?: raw.length
                val line = raw.substring(cursor,end).removeSuffix("\r")
                if (line.trimEnd() == "---" || line.trimEnd() == "...") {
                    return Front(minOf(raw.length,end + 1),id,range)
                }
                if (line.trimStart().startsWith("notes_id",true) ||
                    line.trimStart().startsWith("\"notes_id",true) || line.trimStart().startsWith("'notes_id",true)) {
                    val match = idLine.matchEntire(line) ?: throw GitFormatError()
                    if (id != null) throw GitFormatError()
                    val token = checkNotNull(match.groups[2])
                    id = token.value.lowercase(Locale.ROOT)
                    if (!gitUuid.matches(id)) throw GitFormatError()
                    range = (cursor + token.range.first)..(cursor + token.range.last)
                }
                if (line.startsWith("<<:") || line.startsWith('{') || line.startsWith('[') || line.startsWith('?'))
                    throw GitFormatError()
                cursor = end + 1
            }
            throw GitFormatError()
        }
        private fun newHeader(id: String, time: Long, newline: String) =
            listOf("---","notes_id: \"$id\"","notes_created: \"${Instant.ofEpochMilli(time)}\"","---","")
                .joinToString(newline)

        private fun freePath(body: String, time: Long, id: String, occupied: Set<String>): String {
            val date = Instant.ofEpochMilli(time).atZone(ZoneOffset.UTC)
            val first = body.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().trimStart('#').trim()
            val stem = forbidden.replace(first,"-").trim(' ','.').take(38).dropLastWhile { it.isHighSurrogate() }
                .takeIf { safeSegment(it) } ?: "小记"
            val prefix = "$GIT_ROOT${date.year}/${date.monthValue.toString().padStart(2,'0')}/$stem--"
            val suffix = id.replace("-","")
            return (8..32 step 4).map { "$prefix${suffix.take(it)}.md" }
                .first { gitPathKey(it) !in occupied && validGitPath(it) }
        }
        fun create(body: String, created: Long, occupied: Set<String>, id: String = newGitId()): GitDoc {
            require(gitUuid.matches(id) && body.isNotBlank())
            return GitDoc(freePath(body,created,id,occupied),newHeader(id,created,"\n") + body)
        }
    }
    internal data class Front(val offset: Int, val id: String?, val idRange: IntRange?)
}
