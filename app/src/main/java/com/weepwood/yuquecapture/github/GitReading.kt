package com.weepwood.yuquecapture

import java.net.URI

/** A document link is resolved against a path in this library. It never becomes a file:// URL. */
internal fun gitRelativeTarget(path: String, target: String): String? {
    if (!validGitPath(path) || target.isBlank() || target.length>1024) return null
    val uri=runCatching { URI(target.replace(" ","%20")) }.getOrNull() ?: return null
    val raw=uri.path ?: return null
    if (uri.isAbsolute || uri.rawAuthority!=null || uri.rawQuery!=null || raw.startsWith("/") ||
        '\\' in raw || '\uFFFD' in raw || raw.isBlank()) return null
    val parts=path.split('/').dropLast(1).toMutableList()
    for (piece in raw.split('/')) when (piece) {
        ".." -> if (parts.size>1) parts.removeAt(parts.lastIndex) else return null
        "." -> Unit
        else -> if (safeSegment(piece)) parts+=piece else return null
    }
    return parts.joinToString("/").takeIf(::validGitPath)
}

/** Read-only, bounded native preview for common Markdown. Source bytes are never rebuilt from it. */
internal object GitReading {
    private val inline=Regex("""`[^`\n]{1,500}`|\*\*[^*\n]{1,500}\*\*|~~[^~\n]{1,500}~~|!?\[[^\]\n]{0,250}]\([^)\n]{1,1024}\)""")
    private val heading=Regex("""^#{1,6}\s+""")
    private val task=Regex("""^[-*+] \[([xX ])] """)
    private val bullet=Regex("""^[-*+] """)
    fun render(path: String, source: String): RenderedNote {
        if (source.length>400_000) return RenderedNote(source)
        val out=StringBuilder()
        val marks=mutableListOf<NoteMark>()
        var fence: String?=null
        fun mark(start: Int,kind: String,target: String="") {
            if (start<out.length && marks.size<2048) marks+=NoteMark(start,out.length,kind,target)
        }
        fun format(value: String) {
            var cursor=0
            for (match in inline.findAll(value)) {
                out.append(value,cursor,match.range.first)
                val word=match.value
                val start=out.length
                when (word.first()) {
                    '`' -> { out.append(word.drop(1).dropLast(1)); mark(start,"code") }
                    '*' -> { out.append(word.drop(2).dropLast(2)); mark(start,"bold") }
                    '~' -> { out.append(word.drop(2).dropLast(2)); mark(start,"strike") }
                    else -> {
                        val target=word.substringAfter("](").dropLast(1)
                        val label=word.substringAfter('[').substringBefore("](")
                        val note=gitRelativeTarget(path,target)
                        val url=NoteText.safeLink(target)?.takeIf { it.startsWith("https://",true) }
                        when {
                            word.startsWith("!") -> {
                                out.append("［图片").append(if (label.isEmpty()) "" else " · $label").append("］")
                                mark(start,"placeholder")
                            }
                            note!=null -> {
                                out.append(label.ifEmpty { note.substringAfterLast('/') })
                                mark(start,"git-note",note)
                            }
                            url!=null -> { out.append(label.ifEmpty { url }); mark(start,"link",url) }
                            else -> out.append(word)
                        }
                    }
                }
                cursor=match.range.last+1
            }
            out.append(value,cursor,value.length)
        }
        for (line in source.lineSequence()) {
            val start=out.length
            val marker=line.take(3)
            when {
                fence!=null -> if (marker==fence) fence=null else {
                    out.append(line)
                    mark(start,"code")
                    out.append('\n')
                }
                marker=="```" || marker=="~~~" -> fence=marker
                line.length>4096 || marks.size>=2048 -> out.append(line).append('\n')
                else -> {
                    val h=heading.find(line)
                    val box=task.find(line)
                    when {
                        h!=null -> { format(line.substring(h.range.last+1)); mark(start,"heading") }
                        line.startsWith("> ") -> { format(line.drop(2)); mark(start,"quote") }
                        box!=null -> {
                            out.append(if (box.groupValues[1]==" ") "☐  " else "☑  ")
                            format(line.drop(box.value.length))
                        }
                        bullet.containsMatchIn(line) -> { out.append("•  "); format(line.drop(2)) }
                        else -> format(line)
                    }
                    out.append('\n')
                }
            }
        }
        return RenderedNote(out.toString().trimEnd('\n').ifBlank { source },marks)
    }
}
