package com.weepwood.yuquecapture

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** Converts remote content to inert, readable text. Never executes HTML or fetches resources. */
data class NoteMark(val start: Int, val end: Int, val kind: String, val target: String = "")
data class RenderedNote(val text: String, val marks: List<NoteMark> = emptyList())

object NoteText {
    private val markup = Regex("""(?is)<(?:!doctype\s+html|/?(?:p|div|span|card|lake|html|body|h[1-6]|ul|ol|li|br|blockquote|pre|table|a|strong|em|b|i|img|code|script|style)(?:\s|/?>))""")
    private val ignored = setOf("script","style","head","iframe","object","embed","noscript","template")
    private val blocks = setOf("p","div","section","article","blockquote","h1","h2","h3","h4","h5","h6","pre")
    private val whitespace = Regex("[\\r\\n\\t ]+")
    private fun hidden(element: Element) = element.normalName() in ignored || element.hasAttr("hidden") ||
        element.attr("aria-hidden").equals("true",true)
    fun display(format: String?, source: String?, html: String?, summary: String?): String =
        render(format,source,html,summary).text

    fun render(format: String?, source: String?, html: String?, summary: String?): RenderedNote {
        val f = format.orEmpty().lowercase()
        val src = source.orEmpty()
        val rendered = when {
            f == "lake" || f == "html" || (f != "markdown" && markup.containsMatchIn(src)) -> {
                // Lake source may contain opaque card payloads. Prefer complete rendered HTML
                // when present, never prefer the truncated abstract over full content.
                listOf(html.orEmpty(), src).firstNotNullOfOrNull { raw ->
                    val trimmed = raw.trim()
                    when {
                        trimmed.isBlank() -> null
                        markup.containsMatchIn(raw) || trimmed.startsWith("<") ->
                            richMarkup(raw).takeIf { it.text.isNotBlank() }
                        trimmed.startsWith("data:") || trimmed.startsWith("{") || trimmed.startsWith("[{") -> null
                        else -> RenderedNote(trimmed)
                    }
                }
            }
            src.isNotBlank() -> RenderedNote(src.trim())
            else -> html?.let(::richMarkup)?.takeIf { it.text.isNotBlank() }
        }
        return rendered ?: summary?.let { if (markup.containsMatchIn(it)) richMarkup(it) else RenderedNote(it.trim()) }
            ?.takeIf { it.text.isNotBlank() } ?: RenderedNote("（无文本内容）")
    }
    fun fromMarkup(raw: String): String = richMarkup(raw).text

    // Only user-initiated web links can be opened. No URI or resource is fetched during parsing.
    fun safeLink(raw: String): String? = runCatching {
        val uri = java.net.URI(raw.trim())
        if (uri.scheme?.lowercase() in setOf("https","http") && !uri.host.isNullOrBlank() && uri.userInfo == null) uri.toString() else null
    }.getOrNull()

    fun richMarkup(raw: String): RenderedNote {
        val document = Jsoup.parseBodyFragment(raw)
        val out = StringBuilder()
        val marks = mutableListOf<NoteMark>()
        fun mark(start: Int, end: Int, kind: String, target: String = "") {
            if (start < end) marks.add(NoteMark(start,end,kind,target))
        }
        fun line(count: Int = 1) {
            if (out.isEmpty()) return
            while (out.isNotEmpty() && (out.last() == ' ' || out.last() == '\t')) out.setLength(out.length - 1)
            var existing = 0
            while (existing < count && existing < out.length && out[out.length-1-existing] == '\n') existing++
            repeat((count-existing).coerceAtLeast(0)) { out.append('\n') }
        }
        fun walk(node: Node, pre: Boolean = false, depth: Int = 0, ordinal: Long? = null, itemStart: Int = -1) {
            require(depth <= 128) { "Note markup nesting too deep" }
            if (node is TextNode) {
                val value = node.wholeText.replace('\u00a0',' ').replace("\u200b","").replace("\ufeff","")
                if (pre) out.append(value) else {
                    val normalized = value.replace(whitespace," ")
                    if (normalized != " " || (out.isNotEmpty() && !out.last().isWhitespace())) {
                        out.append(if (out.isEmpty() || out.last().isWhitespace()) normalized.trimStart() else normalized)
                    }
                }
                return
            }
            if (node !is Element) return
            val tag = node.normalName()
            if (hidden(node)) return
            val card = node.attr("data-lake-card").ifBlank { node.attr("data-card-name") }
                .ifBlank { if (tag == "card") node.attr("name") else "" }
            if (tag == "card" || card.isNotBlank()) {
                val start = out.length
                // Walk actual children, not Element.text(): hidden/editor-only nodes stay excluded.
                node.childNodes().forEach { walk(it,pre,depth+1) }
                if (out.substring(start.coerceAtMost(out.length)).isBlank()) {
                    out.setLength(start.coerceAtMost(out.length))
                    out.append(when (card.lowercase()) {
                    "image" -> "[图片]"
                    "video" -> "[视频]"
                    "file","attachment" -> "[附件]"
                    "codeblock","code" -> "[代码块]"
                    "math","formula" -> "[公式]"
                    else -> "[富文本组件]"
                    })
                    mark(start.coerceAtMost(out.length),out.length,"placeholder")
                }
                return
            }
            when (tag) {
                "br" -> { if (out.isNotEmpty()) out.append('\n'); return }
                "img" -> {
                    val start = out.length
                    out.append(node.attr("alt").takeIf { it.isNotBlank() }?.let { "[图片：$it]" } ?: "[图片]")
                    mark(start.coerceAtMost(out.length),out.length,"placeholder")
                    return
                }
                "hr" -> { line(2); out.append("——"); line(2); return }
                "li" -> {
                    line()
                    if (ordinal != null) out.append(ordinal).append(". ") else out.append("• ")
                }
                "tr" -> line()
                "td","th" -> if (node.previousElementSibling() != null) out.append("  |  ")
                in blocks -> if (out.length != itemStart) line(2)
            }
            val start = out.length
            val children = node.childNodes()
            if (tag == "ol") {
                // A counter belongs to its own list. Walking all earlier siblings for every
                // item made long notes quadratic and counted hidden rows as visible ones.
                val reversed = node.hasAttr("reversed")
                var next = node.attr("start").trim().toIntOrNull()?.toLong()
                    ?: if (reversed) children.count { it is Element && it.normalName()=="li" && !hidden(it) }.toLong()
                    else 1L
                for (child in children) {
                    if (child is Element && child.normalName() == "li" && !hidden(child)) {
                        next = child.attr("value").trim().toIntOrNull()?.toLong() ?: next
                        walk(child,pre,depth+1,next)
                        next += if (reversed) -1L else 1L
                    } else walk(child,pre,depth+1)
                }
            } else {
                val prefix = if (tag == "li") start else -1
                for (child in children) walk(child,pre || tag == "pre",depth+1,itemStart = prefix)
            }
            val end = out.length
            when (tag) {
                "strong","b" -> mark(start,end,"bold")
                "em","i" -> mark(start,end,"italic")
                "u" -> mark(start,end,"underline")
                "s","strike","del" -> mark(start,end,"strike")
                "code","pre" -> mark(start,end,"code")
                "blockquote" -> mark(start,end,"quote")
                "h1","h2","h3","h4","h5","h6" -> mark(start,end,"heading")
                "a" -> safeLink(node.attr("href"))?.let { mark(start,end,"link",it) }
            }
            when (tag) {
                "li","tr" -> line()
                in blocks -> line(if (itemStart >= 0) 1 else 2)
            }
        }
        document.body().childNodes().forEach { walk(it) }
        val rawText = out.toString()
        val left = rawText.indexOfFirst { !it.isWhitespace() }
        if (left < 0) return RenderedNote("")
        val right = rawText.indexOfLast { !it.isWhitespace() } + 1
        val adjusted = marks.mapNotNull {
            val start = it.start.coerceIn(left,right)-left
            val end = it.end.coerceIn(left,right)-left
            if (start < end) it.copy(start=start,end=end) else null
        }
        return RenderedNote(rawText.substring(left,right),adjusted)
    }
}
