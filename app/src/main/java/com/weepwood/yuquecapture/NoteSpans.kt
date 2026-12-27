package com.weepwood.yuquecapture

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.TextPaint
import android.text.style.*
import android.view.View

/** Native spans only. Links never launch automatically; the detail page asks for confirmation. */
internal fun FeedRow.styled(dark: Boolean, openNote: ((String) -> Unit)? = null, openLink: ((String) -> Unit)? = null): CharSequence {
    if (marks.isEmpty()) return body
    val result = SpannableString(body)
    val accent = if (dark) 0xff83c6a0.toInt() else 0xff287a55.toInt()
    val subtle = if (dark) 0xffa0ada3.toInt() else 0xff65756a.toInt()
    fun add(span: Any, mark: NoteMark) {
        if (mark.start >= 0 && mark.end <= result.length && mark.start < mark.end)
            result.setSpan(span,mark.start,mark.end,Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    for (mark in marks) when(mark.kind) {
        "bold" -> add(StyleSpan(Typeface.BOLD),mark)
        "italic" -> add(StyleSpan(Typeface.ITALIC),mark)
        "underline" -> add(UnderlineSpan(),mark)
        "strike" -> add(StrikethroughSpan(),mark)
        "heading" -> { add(StyleSpan(Typeface.BOLD),mark); add(RelativeSizeSpan(1.13f),mark) }
        "quote" -> { add(ForegroundColorSpan(subtle),mark); add(StyleSpan(Typeface.ITALIC),mark) }
        "code" -> { add(TypefaceSpan("monospace"),mark); add(BackgroundColorSpan(if(dark) 0xff303a32.toInt() else 0xffe8eee9.toInt()),mark) }
        "placeholder" -> add(ForegroundColorSpan(subtle),mark)
        "match" -> add(BackgroundColorSpan(if (dark) 0xff365a43.toInt() else 0xffccecd7.toInt()),mark)
        "git-note" -> {
            if (openNote==null) { add(ForegroundColorSpan(accent),mark); add(UnderlineSpan(),mark) }
            else add(object : ClickableSpan() {
                override fun onClick(widget: View) = openNote(mark.target)
                override fun updateDrawState(ds: TextPaint) { ds.color=accent; ds.isUnderlineText=true }
            },mark)
        }
        "link" -> NoteText.safeLink(mark.target)?.let { url ->
            if (openLink == null) { add(ForegroundColorSpan(accent),mark); add(UnderlineSpan(),mark) }
            else add(object : ClickableSpan() {
                override fun onClick(widget: View) { openLink(url) }
                override fun updateDrawState(ds: TextPaint) { ds.color = accent; ds.isUnderlineText = true }
            },mark)
        }
    }
    return result
}
