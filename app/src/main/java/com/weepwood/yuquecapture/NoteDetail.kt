package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.text.method.ArrowKeyMovementMethod
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.*

private const val CLIPBOARD_CHARS = 400_000

internal class ReadingDialog(host: Activity) : Dialog(host) {
    var position: () -> ReadingAnchor? = { null }
    fun retain(): ReadingAnchor? = if (isShowing) position() else null
}

/** Save a position in the body, not the old screen's scroll distance. */
private fun TextView.visibleLine(key: String, first: Int, scroll: Int): ReadingAnchor {
    val lines = layout ?: return ReadingAnchor(key)
    val y = (scroll - totalPaddingTop).coerceAtLeast(0)
    val line = lines.getLineForVertical(y)
    return ReadingAnchor(key,first + lines.getLineStart(line),y - lines.getLineTop(line))
}

/** Both the timeline and the offline search supply a full row, never a snippet. */
internal fun Activity.showNoteDetail(
    row: FeedRow, restore: ReadingAnchor? = null, openDocument: ((String) -> Unit)? = null,
    onChanged: () -> Unit
): ReadingDialog {
    val dialog = ReadingDialog(this)
    val anchor = restore?.forRow(row)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val colors = palette
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = designRounded(colors.card)
        val padding = dp(NotesDesign.CARD_PADDING)
        setPadding(padding,dp(8),padding,padding)
    }
    val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    heading.addView(TextView(this).apply {
        text = "小记详情"
        isAccessibilityHeading = true
        textSize = 20f
        setTypeface(null,Typeface.BOLD)
        setTextColor(colors.text)
    },LinearLayout.LayoutParams(0,-2,1f))
    heading.addView(ImageButton(this).apply {
        contentDescription = "关闭"
        setImageResource(R.drawable.ic_close)
        setColorFilter(colors.text)
        background = designRipple(Color.TRANSPARENT)
        setOnClickListener { dialog.dismiss() }
    },LinearLayout.LayoutParams(dp(48),dp(48)))
    content.addView(heading)

    val metadata = TextView(this).apply {
        text = row.metadata()
        textSize = 13f
        setTextColor(colors.muted)
        setPadding(0,0,0,dp(12))
    }
    fun bindText(view: TextView, section: FeedRow) {
        view.text = section.styled(colors.dark,openDocument) { url ->
            AlertDialog.Builder(this).setTitle("打开链接？")
                .setMessage(url).setNegativeButton("取消",null)
                .setPositiveButton("打开") { _,_ -> openNoteLink(url) }.showFor(this)
        }
        view.movementMethod = if (section.marks.any { it.kind == "link" || it.kind=="git-note" })
            LinkMovementMethod.getInstance() else ArrowKeyMovementMethod.getInstance()
    }
    fun reader() = TextView(this).apply {
        textSize = 16f
        setTextColor(colors.text)
        setLineSpacing(dp(4).toFloat(),1f)
        setTextIsSelectable(true)
    }
    // Keep every action in reach in landscape or at a large system font size.
    val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    row.reconcileId?.let { id ->
        row.diagnosticText?.let { detail ->
            body.addView(TextView(this).apply {
                text = detail
                textSize = 13f
                setTextColor(colors.muted)
                setPadding(0,dp(12),0,0)
            })
        }
        body.addView(designAction("核对同步结果",true) {
            dialog.dismiss()
            startActivity(Intent(this,ReconcileActivity::class.java).putExtra("local_id",id))
        },actionBlock())
    }
    if (row.localState == "blocked") {
        body.addView(designAction("查看同步设置",true) {
            dialog.dismiss()
            startActivity(Intent(this,SettingsActivity::class.java))
        },actionBlock())
    }
    val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    if (row.body.length <= CLIPBOARD_CHARS) {
        actions.addView(designAction("复制正文",false) {
            if (copyNote(row.body)) dialog.dismiss()
        },LinearLayout.LayoutParams(0,-2,1f))
    } else {
        actions.addView(TextView(this).apply {
            text = "长按正文可分段复制"
            textSize = 13f
            setTextColor(colors.muted)
        },LinearLayout.LayoutParams(0,-2,1f))
    }
    val second = when {
        row.localId != null && row.localState != null && canRemoveLocal(row.localState) ->
            designAction("移除本地",false) {
                confirmLocalRemoval(row.localId,row.localState) { dialog.dismiss(); onChanged() }
            }.apply { setTextColor(if (colors.dark) 0xffffa8a0.toInt() else 0xffad332d.toInt()) }
        row.cloudId != null -> designAction("去语雀管理",false) {
            openNoteLink("https://www.yuque.com/dashboard/notes")
        }
        else -> null
    }
    if (second != null) {
        actions.addView(second,LinearLayout.LayoutParams(0,-2,1f).apply { marginStart = dp(NotesDesign.ACTION_GAP) })
    }
    body.addView(actions,actionBlock())
    // A reader who has scrolled away from a match should not be sent back to it.
    val target = if (anchor != null) anchor.offset else row.marks.firstOrNull { it.kind == "match" }?.start
    val maximum = (window.decorView.height * .72f).toInt().coerceAtLeast(dp(120))
    var locate: () -> Unit = {}
    if (row.body.length <= NoteSections.INLINE_LIMIT) {
        val text = reader().also { bindText(it,row) }
        body.addView(metadata,0)
        body.addView(text,1)
        val scroll = object : ScrollView(this) {
            override fun onMeasure(w: Int, h: Int) {
                val limit = if (MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED) maximum
                    else minOf(MeasureSpec.getSize(h),maximum)
                super.onMeasure(w,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST))
            }
        }
        scroll.addView(body,FrameLayout.LayoutParams(-1,-2))
        content.addView(scroll,LinearLayout.LayoutParams(-1,-2))
        dialog.position = {
            when {
                !scroll.canScrollVertically(-1) -> ReadingAnchor(row.key)
                !scroll.canScrollVertically(1) -> ReadingAnchor(row.key,atEnd = true)
                scroll.scrollY <= text.top -> ReadingAnchor(row.key)
                else -> text.visibleLine(row.key,0,scroll.scrollY - text.top)
            }
        }
        locate = {
            scroll.onFirstLayout {
                if (anchor?.atEnd == true) scroll.scrollTo(0,body.height)
                else if (target != null) {
                    val y = text.top + text.lineTop(target)
                    if (anchor != null) scroll.scrollTo(0,y + anchor.clipped)
                    else if (y > scroll.height * 2 / 3) scroll.scrollTo(0,y - scroll.height / 3)
                }
            }
        }
    } else {
        // Layout only the visible parts. A single TextView would measure the complete
        // document before the first frame and could spend seconds on a giant paragraph.
        val sections = NoteSections(row)
        val list = ListView(this).apply {
            divider = null
            dividerHeight = 0
            isFastScrollEnabled = true
            addHeaderView(metadata,null,false)
            addFooterView(body,null,false)
            adapter = object : BaseAdapter() {
                override fun getCount() = sections.count
                override fun getItem(position: Int) = sections[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun isEnabled(position: Int) = false
                override fun areAllItemsEnabled() = false
                override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                    val text = recycled as? TextView ?: reader().apply { includeFontPadding = false }
                    bindText(text,getItem(position))
                    return text
                }
            }
        }
        content.addView(list,LinearLayout.LayoutParams(-1,maximum))
        dialog.position = {
            val index = list.firstVisiblePosition - list.headerViewsCount
            val text = list.getChildAt(0) as? TextView
            when {
                !list.canScrollVertically(-1) -> ReadingAnchor(row.key)
                !list.canScrollVertically(1) -> ReadingAnchor(row.key,atEnd = true)
                index !in 0 until sections.count || text == null -> ReadingAnchor(row.key)
                else -> text.visibleLine(row.key,sections.start(index),-text.top)
            }
        }
        if (anchor?.atEnd == true) list.setSelection(list.count - 1)
        else if (target != null) {
            val index = sections.indexOf(target)
            val position = index + list.headerViewsCount
            val offset = target - sections.start(index)
            if (index > 0 || anchor != null) list.setSelection(position)
            locate = {
                list.onFirstLayout {
                    val view = list.getChildAt(position - list.firstVisiblePosition) as? TextView
                    if (view != null) {
                        val line = view.lineTop(offset)
                        // scrollListBy clamps to a single viewport. An explicit row offset
                        // also reaches a match many screens into this paragraph.
                        if (anchor != null) list.setSelectionFromTop(position,-line - anchor.clipped)
                        else if (view.top + line > list.height * 2 / 3)
                            list.setSelectionFromTop(position,list.height / 3 - line)
                    }
                }
            }
        }
    }
    dialog.setContentView(content)
    dialog.setCanceledOnTouchOutside(true)
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    dialog.show()
    val width = (window.decorView.width - dp(NotesDesign.PAGE_MARGIN*2)).coerceIn(1,dp(560))
    dialog.window?.setLayout(width,-2)
    locate()
    return dialog
}

private fun TextView.lineTop(offset: Int): Int {
    val current = layout ?: return 0
    return totalPaddingTop + current.getLineTop(current.getLineForOffset(offset.coerceIn(0,length())))
}

private fun View.onFirstLayout(action: () -> Unit) {
    viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            viewTreeObserver.removeOnPreDrawListener(this)
            action()
            return true
        }
    })
}

internal fun Activity.openNoteLink(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }
        .onFailure { Toast.makeText(this,"无法打开链接",Toast.LENGTH_SHORT).show() }
}

internal fun Activity.copyNote(body: String): Boolean {
    // Large strings can exceed the system clipboard's IPC budget before the service
    // can return a result. Keep the reader open so a smaller selection can be copied.
    if (body.length > CLIPBOARD_CHARS) {
        Toast.makeText(this,"正文过长，请长按选中部分文字再复制",Toast.LENGTH_LONG).show()
        return false
    }
    val clip = ClipData.newPlainText("小记",body)
    if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true) }
    }
    return try {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(this,"已复制正文",Toast.LENGTH_SHORT).show()
        true
    } catch (_: Exception) {
        Toast.makeText(this,"复制失败，请选取部分正文后重试",Toast.LENGTH_SHORT).show()
        false
    }
}
