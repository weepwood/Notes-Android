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
}
