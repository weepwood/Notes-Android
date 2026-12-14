package com.weepwood.yuquecapture

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/** Converts remote content to inert, readable text. Never executes HTML or fetches resources. */
object NoteText {
    private val markup = Regex("""(?is)<(?:!doctype\s+html|/?(?:p|div|span|card|lake|html|body|h[1-6]|ul|ol|li|br|blockquote|pre|table|a|strong|em|b|i|img|code|script|style)(?:\s|/?>))""")
    private val ignored = setOf("script","style","head","iframe","object","embed","noscript","template")
    private val blocks = setOf("p","div","section","article","blockquote","h1","h2","h3","h4","h5","h6","pre")
    fun display(format: String?, source: String?, html: String?, summary: String?): String {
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
                            fromMarkup(raw).takeIf { it.isNotBlank() }
                        trimmed.startsWith("data:") || trimmed.startsWith("{") || trimmed.startsWith("[{") -> null
                        else -> trimmed
                    }
                }
            }
            src.isNotBlank() -> src.trim()
            else -> html?.let(::fromMarkup)?.takeIf { it.isNotBlank() }
        }
        return rendered ?: summary?.let { if (markup.containsMatchIn(it)) fromMarkup(it) else it.trim() }
            ?.takeIf { it.isNotBlank() } ?: "（无文本内容）"
    }
    fun fromMarkup(raw: String): String {
        val document = Jsoup.parseBodyFragment(raw)
        val out = StringBuilder()
        fun line(count: Int = 1) {
            if (out.isEmpty()) return
            while (out.isNotEmpty() && (out.last() == ' ' || out.last() == '\t')) out.setLength(out.length - 1)
            var existing = 0
            while (existing < out.length && out[out.length-1-existing] == '\n') existing++
            repeat((count-existing).coerceAtLeast(0)) { out.append('\n') }
        }
        fun walk(node: Node, pre: Boolean = false) {
            if (node is TextNode) {
                val value = node.wholeText.replace('\u00a0',' ').replace("\u200b","").replace("\ufeff","")
                if (pre) out.append(value) else {
                    val normalized = value.replace(Regex("[\\r\\n\\t ]+")," ")
                    if (normalized != " " || (out.isNotEmpty() && !out.last().isWhitespace())) {
                        out.append(if (out.isEmpty() || out.last().isWhitespace()) normalized.trimStart() else normalized)
                    }
                }
                return
            }
            if (node !is Element) return
            val tag = node.normalName()
            if (tag in ignored || node.hasAttr("hidden") || node.attr("aria-hidden") == "true") return
            val card = node.attr("data-lake-card").ifBlank { node.attr("data-card-name") }
                .ifBlank { if (tag == "card") node.attr("name") else "" }
            if (tag == "card" || card.isNotBlank()) {
                val visible = node.text().trim()
                if (visible.isNotBlank()) out.append(visible)
                else out.append(when (card.lowercase()) {
                    "image" -> "[图片]"
                    "video" -> "[视频]"
                    "file","attachment" -> "[附件]"
                    "codeblock","code" -> "[代码块]"
                    "math","formula" -> "[公式]"
                    else -> "[富文本组件]"
                })
                return
            }
            when (tag) {
                "br" -> { if (out.isNotEmpty()) out.append('\n'); return }
                "img" -> { out.append(node.attr("alt").ifBlank { "[图片]" }); return }
                "hr" -> { line(2); out.append("——"); line(2); return }
                "li" -> {
                    line()
                    val parent = node.parent()
                    if (parent?.normalName() == "ol") {
                        val start = parent.attr("start").toIntOrNull() ?: 1
                        val index = node.previousElementSiblings().count { it.normalName() == "li" }
                        out.append("${start+index}. ")
                    } else out.append("• ")
                }
                "tr" -> line()
                "td","th" -> if (node.previousElementSibling() != null) out.append("  |  ")
                in blocks -> line(2)
            }
            node.childNodes().forEach { walk(it,pre || tag == "pre") }
            when (tag) {
                "li","tr" -> line()
                in blocks -> line(2)
            }
        }
        document.body().childNodes().forEach { walk(it) }
        return out.toString().trim()
    }
}
