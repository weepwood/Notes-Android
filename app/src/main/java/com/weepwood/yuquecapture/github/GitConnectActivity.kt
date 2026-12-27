package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*

internal fun Intent.loginTicket(): String? {
    val uri=data ?: return null
    if (action!=Intent.ACTION_VIEW || uri.scheme!="https" || uri.encodedAuthority!=BuildConfig.NOTES_AUTH_HOST ||
        uri.encodedPath!="/android/complete" || uri.fragment!=null ||
        uri.encodedQuery?.matches(Regex("ticket=[a-zA-Z0-9_-]{43}"))!=true) return null
    return uri.getQueryParameter("ticket")
}

/** This exported Activity accepts only an opaque handoff. It cannot name a library or grant access. */
internal class GitCallbackActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val ticket=intent.loginTicket()
        if (state==null && ticket!=null && GitLogin(this).waiting()) {
            startActivity(Intent(this,GitConnectActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("ticket",ticket))
        }
        finish()
    }
}

internal class GitConnectActivity : Activity() {
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private lateinit var pinBox: LinearLayout
    private lateinit var pin: EditText
    private lateinit var repo: EditText
    private lateinit var token: EditText
    private lateinit var retry: Button
    private val configured get() = BuildConfig.NOTES_APP_SLUG.isNotEmpty()
    private var busy=false
    private val login by lazy { GitLogin(applicationContext) }
    private val install get() = "https://github.com/apps/${BuildConfig.NOTES_APP_SLUG}/installations/new"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        body=showForm("连接 GitHub")
        status=notice(body)
        val start=columnCard(body,"准备个人私有仓库",
            "使用自己的专用仓库，例如 notes-vault。新建时选择 Private 并添加 README。请勿选择代码仓库。")
        addButton(start,"前往 GitHub 创建仓库") { external("https://github.com/new") }
        val auth=columnCard(body,"GitHub 网页授权",
            if (configured) "首次使用请先安装应用，仅选择一个笔记仓库。登录和授权会在系统浏览器中进行。"
            else "此版本尚未配置网页登录服务。你可以使用下方的细粒度令牌，或暂时只在本机记录。")
        if (configured) {
            addButton(auth,"选择要授权的仓库") { external(install) }
            addButton(auth,"使用 GitHub 登录",true) {
                perform("正在准备登录…",{
                    val flow=GitOAuth().start()
                    login.start(flow,intent.getStringExtra("reconnect"))
                    flow.browser
                }) { url ->
                    pinBox.visibility=View.VISIBLE
                    status.report("请在浏览器完成登录，然后返回小记。")
                    external(url)
                }
            }
        }
        pinBox=columnCard(body,"浏览器未自动返回？","输入浏览器显示的 8 位一次性验证码。")
        pin=EditText(this).apply {
            inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            isSingleLine=true; isSaveEnabled=false; hint="一次性验证码"
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        pinBox.addView(pin,paddingAbove())
        addButton(pinBox,"完成登录") {
            val code=pin.text.toString().trim()
            pin.text.clear()
            redeem(code)
        }
        pinBox.visibility=if (configured && login.waiting()) View.VISIBLE else View.GONE
        retry=addButton(auth,"重新检查已授权仓库") {
            perform("正在核对账号与仓库…",{
                val candidate=login.candidate() ?: throw GitFailure(GitIssue.LOGIN)
                inspect(candidate,null)
            },::preview)
        }
        retry.visibility=if (configured) View.VISIBLE else View.GONE
        if (configured) addButton(auth,"清除未完成的登录") {
            perform("正在清除…",{ login.clear() }) {
                pinBox.visibility=View.GONE
                status.report("已清除本机待确认的登录。现有笔记库不受影响。")
            }
        }
        val advanced=columnCard(body,"使用细粒度令牌",
            "只为这个私有仓库创建 Fine-grained Token。Contents 选择 Read and write，Metadata 保留只读。令牌用本机密钥加密，不会写进笔记或备份。")
        addButton(advanced,"前往 GitHub 创建令牌") { external("https://github.com/settings/personal-access-tokens/new") }
        repo=EditText(this).apply {
            isSingleLine=true; hint="仓库名（如 notes-vault）"
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
        }
        token=EditText(this).apply { hint="Fine-grained Token"; privateInput() }
        advanced.addView(repo,paddingAbove())
        advanced.addView(token,paddingAbove())
        addButton(advanced,"检查私有仓库",!configured) {
            val name=repo.text.toString().trim()
            val value=token.text.toString().trim()
            token.text.clear()
            if (!validRepoName(name) || !validGitCredential(value) || !value.startsWith("github_pat_")) {
                message("请填写不带用户名的仓库名，并使用细粒度令牌")
                return@addButton
            }
            perform("正在检查私有仓库…",{ inspect(GitGrant.personal(value),name) },::preview)
        }
        body.addView(mdLabel("GitHub、获准的协作者和应用可以阅读仓库里的普通 Markdown。删除当前文件不会自动清除历史。",13f,true),paddingAbove(18))
        if (state==null) acceptTicket(intent)
    }

    private fun <T> perform(info: String,task: ()->T,success: (T)->Unit) {
        if (busy) return
        busy=true
        status.report(info)
        body.post { (body.parent as? ScrollView)?.smoothScrollTo(0,0) }
        background(gitNetwork,failed={ error ->
            busy=false
            status.report(error.explain())
            pinBox.visibility=if(configured && login.waiting()) View.VISIBLE else View.GONE
        },task=task) {
            busy=false
            status.report("")
            success(it)
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        acceptTicket(intent)
    }
    private fun acceptTicket(incoming: Intent) {
        val ticket=incoming.getStringExtra("ticket") ?: return
        incoming.removeExtra("ticket")
        if (configured) redeem(ticket)
    }
    private fun redeem(ticket: String) {
        perform("正在核验 GitHub 授权…",{
            val flow=login.read()
            val grant=GitOAuth().exchange(flow,ticket)
            login.completed(flow,grant)
            inspect(grant,null)
        },::preview)
    }

    private class Verified(val preview: GitPreview,val grant: GitGrant,val existing: String?)
    private fun inspect(grant: GitGrant,name: String?): Verified {
        val api=GitRepository(GitHttps.github(grant.access))
        val preview=api.preview(name)
        preview.tree.checkCapacity(emptyList())
        val match=existingLibrary(preview.repo)
        if (grant.isApp) login.checkTarget(grant,match)
        val intended=intent.getStringExtra("reconnect")
        gitRequire(intended==null || intended==match,GitIssue.CHANGED)
        return Verified(preview,grant,match)
    }
    private fun existingLibrary(repo: GitRepo) =
        GitLibraries(applicationContext).all().keys.firstOrNull { id ->
            GitStore(applicationContext,id).use { s ->
                val old=s.binding()
                old?.repository==repo.repository && old.owner.id==repo.owner.id
            }
        }

    private fun preview(value: Verified) {
        pinBox.visibility=View.GONE
        val preview=value.preview
        val tree=preview.tree
        val r=preview.repo
        val introduction = if (tree.marker==null) "首次启用会创建 .notes/vault.json，已有 Markdown 保留原样。"
            else "将读取已有库标识和远端版本。"
        val pending = if (value.existing==null) "上传原有小记 0 篇。" else "将恢复此库原有的同步队列。"
        val size=(tree.blobs.values.sumOf { it.size.toLong() }+1023)/1024
        val other=if (tree.extraRootItems==0) "" else
            "仓库根目录另有 ${tree.extraRootItems} 项。建议使用专用空白仓库，检查自动化流程能否读取笔记。\n\n"
        val detail="${r.fullName} · 私有\n分支 ${r.branch} · notes/\n" +
            "Markdown ${tree.blobs.size} 篇 · $size KiB\n暂不处理 ${tree.skipped+tree.blocked.size} 个文件\n\n" +
            "$other$introduction$pending\n\n令牌具备仓库级内容权限。笔记会以可读明文写入 Git 历史。"
        confirm("核对同步范围",detail,"启用同步") {
            perform("正在保存授权…",{
                val app=applicationContext
                val id=value.existing ?: newGitId()
                withGitLock("repository-" + r.repository) {
                    gitRequire(existingLibrary(r)==value.existing,GitIssue.CHANGED)
                    withGitLock(id) {
                        val api=GitRepository(GitHttps.github(value.grant.access))
                        gitRequire(api.verify(r)==tree.head,GitIssue.HEAD)
                        if (value.grant.isApp) login.checkTarget(value.grant,value.existing)
                        GitStore(app,id).use { it.install(preview,value.grant) }
                        GitLibraries(app).remember(id,r.fullName)
                        GitWorker.cancel(app,id)
                        scheduleGit(app,id,true)
                        if (value.grant.isApp) runCatching {
                            login.clearIfSame(value.grant)
                        }
                    }
                }
                id
            }) { id ->
                showLibrary(id)
                finish()
            }
        }
    }
}
