package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executor

internal const val LIBRARY = "markdown_library"
internal const val NOTE_KEY = "note_key"
internal const val DRAFT_KEY = "draft_key"
internal const val LIBRARY_YUQUE = "com.weepwood.yuquecapture.YUQUE"
internal fun Context.gitIntent(page: Class<out Activity>,library: String,key: String?=null) =
    Intent(this,page).putExtra(LIBRARY,library).putExtra(NOTE_KEY,key)
internal val Activity.libraryId get() = checkNotNull(intent.getStringExtra(LIBRARY))
internal val Activity.pageId get() = checkNotNull(intent.getStringExtra(NOTE_KEY))
internal val Activity.openWindow get() = !isFinishing && !isDestroyed
internal fun Activity.message(value: String) = Toast.makeText(this,value,Toast.LENGTH_SHORT).show()
internal fun gitDate(epoch: Long) = if (epoch<=0L) "尚未核对" else
    DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epoch))
internal fun Throwable.explain() = when (this) {
    is GitStaleEditor -> "版本已变化，请重新核对。未提交的内容保留在草稿中。"
    is ArchiveProblem -> message ?: "备份无法处理"
    is GitFailure -> issue.hint
    is GitFormatError -> "无法安全识别文件头，请检查 Markdown 格式。"
    is java.io.IOException -> GitIssue.NETWORK.hint
    is android.database.SQLException -> GitIssue.STORAGE.hint
    else -> "操作未完成，请核对当前笔记库和存储空间。"
}
internal fun Activity.external(url: String) {
    val uri = Uri.parse(url)
    require(uri.scheme=="https" && uri.userInfo==null && uri.port==-1 &&
        (uri.host=="github.com" || uri.host==BuildConfig.NOTES_AUTH_HOST))
    try { startActivity(Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
    catch (_: android.content.ActivityNotFoundException) { message("请先安装可用的浏览器") }
}
internal fun Activity.confirm(title: String,body: String,button: String,run: ()->Unit) {
    AlertDialog.Builder(this).setTitle(title).setMessage(body)
        .setNegativeButton("取消",null).setPositiveButton(button) { _,_ -> run() }.showFor(this)
}
internal fun <T> Activity.background(executor: Executor = gitDisk, failed: (Throwable)->Unit = { message(it.explain()) },
                                     task: ()->T, success: (T)->Unit) {
    executor.execute {
        val result = runCatching(task)
        runOnUiThread { if (openWindow) result.fold(success,failed) }
    }
}
internal fun Activity.mdLabel(value: String, size: Float=15f, muted: Boolean=false, bold: Boolean=false) =
    TextView(this).apply {
        text=value; textSize=size
        setTextColor(if (muted) palette.muted else palette.text)
        if (bold) setTypeface(null,Typeface.BOLD)
        setLineSpacing(dp(3).toFloat(),1f)
    }
/** Insets on Android 11+ and adjustResize on Android 10 both reduce the usable height. */
internal class GitColumn(context: Context) : LinearLayout(context) {
    var onCompact: ((Boolean)->Unit)? = null
    var compact: Boolean = false
        private set
    private var initialized=false
    init { orientation=VERTICAL }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height=MeasureSpec.getSize(heightMeasureSpec)-paddingTop-paddingBottom
        val small=height<context.dp(if (resources.configuration.fontScale>=1.4f) 330 else 270)
        if (!initialized || small!=compact) {
            initialized=true
            compact=small
            onCompact?.invoke(small)
        }
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }
}

internal fun Activity.stack(pad: Int=0) = LinearLayout(this).apply {
    orientation=LinearLayout.VERTICAL
    val p=dp(pad)
    setPadding(p,p,p,p)
}
internal fun Activity.paddingAbove(n: Int=10) = LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(n) }
internal fun Activity.columnCard(parent: LinearLayout,heading: String,detail: String = ""): LinearLayout {
    val panel=stack(16).apply { background=designRounded(palette.card) }
    parent.addView(panel,paddingAbove(12))
    panel.addView(mdLabel(heading,17f,bold=true).apply { isAccessibilityHeading=true })
    if (detail.isNotEmpty()) panel.addView(mdLabel(detail,14f,true),paddingAbove(6))
    return panel
}
internal fun Activity.addButton(parent: LinearLayout,title: String, primary: Boolean=false, click: ()->Unit): Button {
    val button=designAction(title,primary,click)
    parent.addView(button,paddingAbove())
    return button
}
internal fun Activity.showForm(title: String): LinearLayout {
    val root = stack().apply { setBackgroundColor(palette.background) }
    setContentView(root)
    insets(root,0)
    root.addView(pageHeader(title))
    val body = stack().apply { setPadding(dp(14),0,dp(14),dp(32)) }
    root.addView(ScrollView(this).apply { addView(body) },LinearLayout.LayoutParams(-1,0,1f))
    return body
}
internal fun Activity.notice(parent: LinearLayout): TextView =
    mdLabel("",14f).apply {
        setTextColor(palette.attention)
        accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility=View.GONE
        parent.addView(this,paddingAbove())
    }
internal fun TextView.report(message: String) {
    text=message; visibility=if(message.isEmpty()) View.GONE else View.VISIBLE
}
internal fun Activity.openLibraries() {
    startActivity(Intent(this,GitLibrariesActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
}
internal fun Activity.showLibrary(id: String) {
    startActivity(gitIntent(GitHomeActivity::class.java,id).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
}
internal fun Activity.afterGitChange(id: String) {
    gitChanges.publish()
    scheduleGit(applicationContext,id)
}
internal open class GitWindow : Activity() {
    private val listener: () -> Unit = {
        runOnUiThread { if (openWindow && watching) refreshView() }
    }
    private var watching = false
    override fun onStart() {
        super.onStart()
        watching=true
        gitChanges.add(listener)
        refreshView()
    }
    override fun onStop() {
        watching=false
        gitChanges.remove(listener)
        super.onStop()
    }
    open fun refreshView() {}
}

internal class GitRows(private val host: Activity) : BaseAdapter() {
    var rows: List<GitSummary> = emptyList()
        set(value) { field=value; notifyDataSetChanged() }
    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = position.toLong()
    private class Cell(val heading: TextView,val preview: TextView,val status: TextView)
    override fun getView(position: Int, recycled: View?, parent: ViewGroup): View = with(host) {
        val root = recycled as? LinearLayout ?: stack().apply {
            setPadding(dp(12),dp(5),dp(12),dp(5))
            val box = stack(15).apply { background=designRipple(palette.card) }
            val heading = mdLabel("",17f,bold=true).apply { maxLines=2; ellipsize=TextUtils.TruncateAt.END }
            val preview = mdLabel("",15f).apply { maxLines=4; ellipsize=TextUtils.TruncateAt.END }
            val status = mdLabel("",13f,true)
            box.addView(heading)
            box.addView(preview,paddingAbove(5))
            box.addView(status,paddingAbove(10))
            addView(box)
            tag = Cell(heading,preview,status)
        }
        val item=getItem(position)
        val cell=root.tag as Cell
        val plain=GitReading.render(item.path,item.preview).text.trim()
        cell.heading.text=plain.substringBefore('\n').ifBlank { item.path.substringAfterLast('/') }
        cell.preview.text=plain.substringAfter('\n',"").trim()
        cell.preview.visibility=if(cell.preview.text.isEmpty()) View.GONE else View.VISIBLE
        cell.status.text=getString(R.string.md_status,item.status,gitDate(item.time))
        cell.status.setTextColor(if (item.status in listOf("待处理","超限 · 仅本机")) palette.attention else palette.muted)
        root
    }
}
