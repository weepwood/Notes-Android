package com.weepwood.yuquecapture

import org.junit.Assert.*
import org.junit.Test

class NoteTextTest {
    @Test fun lakeParagraphsAndEntities() {
        assertEquals("第一段 & 内容\n\n第二段\n下一行",NoteText.display("lake",
            "<div data-lake-element='root'><p data-lake-id='a'><span>第一段 &amp; 内容</span></p><p>第二段<br>下一行</p></div>",null,null))
    }
    @Test fun htmlFallbackBeforeSummary() {
        assertEquals("完整正文",NoteText.display("lake",null,"<p>完整正文</p>","摘要"))
    }
    @Test fun renderedHtmlPreferredForLakeCards() {
        assertEquals("完整代码",NoteText.display("lake","<card name='codeblock'></card>","<pre>完整代码</pre>","摘要"))
    }
    @Test fun opaqueLakePayloadUsesSafeFallback() {
        assertEquals("摘要",NoteText.display("lake","data:%7B%7D",null,"摘要"))
    }
    @Test fun markdownPreservesLiteralTags() {
        val text = "示例 <p> 不应被删掉\n\n第二段"
        assertEquals(text,NoteText.display("markdown",text,"<p>别的内容</p>",null))
    }
    @Test fun unknownFormatDetectsLake() {
        assertEquals("内容",NoteText.display(null,"<p data-lake-id='x'>内容</p>",null,null))
    }
    @Test fun cardsAndLists() {
        assertEquals("• 第一项\n• 第二项\n\n[图片]",NoteText.fromMarkup("<ul><li>第一项</li><li>第二项</li></ul><p><card name='image' value='data:%7B%7D'></card></p>"))
    }
    @Test fun unsafeElementsAreInert() {
        assertEquals("正常\n\n[图片]",NoteText.fromMarkup("<script>alert(1)</script><style>abc</style><p>正常</p><p><img src='https://example.invalid/x' onerror='bad()'></p><iframe>bad</iframe>"))
    }
    @Test fun summaryAndEmpty() {
        assertEquals("摘要",NoteText.display("lake",null,null,"<p>摘要</p>"))
        assertEquals("（无文本内容）",NoteText.display(null,null,null,null))
    }
    @Test fun ordinaryTextAndWhitespace() {
        assertEquals("A < B\n\n第二段",NoteText.display(null,"A < B\n\n第二段",null,null))
    }
    @Test fun orderedListAndMalformedMarkup() {
        assertEquals("3. A\n4. B",NoteText.fromMarkup("<ol start='3'><li>A<li>B</ol>"))
    }
    @Test fun orderedListsUseIndependentCountersAndVisibleItemValues() {
        val html = "<ol start='7'><li hidden>skip</li><li>A<ol><li>inner</li><li value='8'>changed</li></ol></li>" +
            "<li aria-hidden='true'>skip</li><li>B</li><li value='-1'>C</li><li>D</li></ol>" +
            "<ol reversed><li>last</li><li hidden>skip</li><li>first</li></ol>"
        assertEquals("7. A\n1. inner\n8. changed\n8. B\n-1. C\n0. D\n2. last\n1. first",NoteText.fromMarkup(html))
    }
    @Test fun lakeParagraphsDoNotLeaveTheirListMarkersBehind() {
        val result = NoteText.richMarkup("<ol><li><p><b>甲</b></p></li><li><p>乙</p><p>补充</p></li></ol>")
        assertEquals("1. 甲\n2. 乙\n\n补充",result.text)
        assertEquals(NoteMark(3,4,"bold"),result.marks.single())
    }
    @Test fun tenThousandListItemsHaveContinuousOrdinals() {
        val result = NoteText.richMarkup("<ol>" + "<li>书单</li>".repeat(10_000) + "</ol>")
        assertEquals(10_000,result.text.lineSequence().count())
        assertTrue(result.text.startsWith("1. 书单\n2. 书单"))
        assertTrue(result.text.endsWith("9999. 书单\n10000. 书单"))
        assertTrue(result.marks.isEmpty())
    }
    @Test fun retainsNativeMarksAndOffsets() {
        val result = NoteText.richMarkup("<p> <strong>粗体</strong> <em>斜体</em></p><h2>标题</h2><pre><code>a &lt; b</code></pre>")
        assertEquals("粗体 斜体\n\n标题\n\na < b",result.text)
        fun text(kind: String) = result.marks.first { it.kind==kind }.let { result.text.substring(it.start,it.end) }
        assertEquals("粗体",text("bold"))
        assertEquals("斜体",text("italic"))
        assertEquals("标题",text("heading"))
        assertEquals("a < b",text("code"))
    }
    @Test fun linksAreRestrictedToOrdinaryWebUrls() {
        val result = NoteText.richMarkup("<p><a href='https://example.com/a'>合法</a> <a href='javascript:alert(1)'>危险</a> <a href='file:///tmp/a'>文件</a></p>")
        assertEquals("合法 危险 文件",result.text)
        assertEquals("https://example.com/a",result.marks.single().target)
        assertNull(NoteText.safeLink("https://a@example.com/"))
        assertNull(NoteText.safeLink("//example.com/a"))
    }
    @Test fun hiddenCardChildrenDoNotLeakAndImagesArePlaceholders() {
        val result = NoteText.richMarkup("<p><card name='image'><span aria-hidden='TRUE'>隐藏载荷</span></card><img src='https://example.invalid/a' alt='说明'></p>")
        assertEquals("[图片][图片：说明]",result.text)
        assertEquals(2,result.marks.count { it.kind=="placeholder" })
    }
    @Test fun preservesMarksThroughFeedMerge() {
        val parsed = NoteText.richMarkup("<p><b>正文</b></p>")
        val row = FeedModel.merge(emptyList(),listOf(CloudNote(1,parsed.text,10,parsed.marks))).single()
        assertEquals(parsed.marks,row.marks)
        assertEquals(parsed.text,row.body)
    }
    @Test fun pathologicalNestingIsRejectedInsteadOfOverflowingStack() {
        val raw = "<div>".repeat(140) + "text" + "</div>".repeat(140)
        assertTrue(runCatching { NoteText.richMarkup(raw) }.isFailure)
    }
}
