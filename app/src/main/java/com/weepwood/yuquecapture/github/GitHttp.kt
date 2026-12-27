package com.weepwood.yuquecapture

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

internal enum class GitIssue(val hint: String) {
    NETWORK("网络暂不可用，原文仍保存在本机"),
    LOGIN("凭据过期或已失效，请重新连接"),
    CONSENT("请只为本人的一个私有笔记仓库安装应用，并授予内容读写权限"),
    PRIVATE("请使用本人拥有、已初始化的私有仓库，确认未转移、归档或停用"),
    CHANGED("账号、仓库或分支身份已变化，已停止同步"),
    BRANCH("未找到可读的默认分支，请添加 README 初始化仓库，并核对权限"),
    PERMISSION("没有仓库权限或分支受保护，请检查授权和分支规则"),
    THROTTLE("GitHub 请求受限，将按服务要求延后重试"),
    SIZE("文件列表或本次数据过大，已保留原文并停止写入"),
    FORMAT("响应或库标识无法核验，已保留原文"),
    HISTORY("无法确认分支历史连续，请核对仓库与本机副本"),
    HEAD("分支已有新版本，将重新比较"),
    UNCERTAIN("提交结果待核对，不会自动重发"),
    PAUSED("同步已暂停，本地仍可编辑"),
    PARTIAL("正在分段获取文件，完整核验后再上传"),
    PIN("验证码错误或已失效，请查看浏览器或重新登录"),
    BROKER("当前安装包未配置登录服务，可使用专用令牌连接"),
    STORAGE("本机保存失败，请检查可用空间后重试")
}
internal class GitFailure(val issue: GitIssue, val retryAt: Long = 0) : IOException(issue.name)
internal fun gitRequire(ok: Boolean, issue: GitIssue = GitIssue.FORMAT) {
    if (!ok) throw GitFailure(issue)
}
internal fun GitIssue.stopAutomatically() = this !in setOf(
    GitIssue.NETWORK,GitIssue.THROTTLE,GitIssue.HEAD,GitIssue.PARTIAL,GitIssue.UNCERTAIN)
internal fun Throwable.gitFailure() = when (this) {
    is GitFailure -> this
    is java.nio.charset.CharacterCodingException -> GitFailure(GitIssue.FORMAT)
    is android.database.sqlite.SQLiteException -> GitFailure(GitIssue.STORAGE)
    is IOException -> GitFailure(GitIssue.NETWORK)
    else -> GitFailure(GitIssue.FORMAT)
}
internal class GitResponse(val status: Int, val body: String, val limitAt: Long = 0) {
    fun parsed(): Any {
        val reader = JSONTokener(body)
        val value = reader.nextValue()
        gitRequire(reader.nextClean() == '\u0000' && '\u0000' !in body)
        return value
    }
    fun checked(): GitResponse {
        val issue = when {
            status in 200..299 -> return this
            status == 401 -> GitIssue.LOGIN
            status == 429 || status == 403 && (limitAt > 0 ||
                body.contains("rate limit",ignoreCase=true)) -> GitIssue.THROTTLE
            status in 300..399 -> GitIssue.CHANGED
            status == 408 || status >= 500 -> GitIssue.NETWORK
            status == 403 || status == 404 || status == 409 || status == 422 -> GitIssue.PERMISSION
            else -> GitIssue.FORMAT
        }
        throw GitFailure(issue,limitAt)
    }
    fun json(): JSONObject = checked().parsed() as? JSONObject ?: throw GitFailure(GitIssue.FORMAT)
}
internal fun interface GitTransport {
    fun request(path: String, post: JSONObject?): GitResponse
}

internal fun gitSegment(s: String) = URLEncoder.encode(s,"UTF-8").replace("+","%20")
internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
internal fun JSONObject.string(key: String): String = (get(key) as? String)?.takeIf { it.isNotBlank() }
    ?: throw GitFailure(GitIssue.FORMAT)
internal fun JSONObject.positive(key: String): Long {
    val n = get(key)
    return (if (n is Long || n is Int) (n as Number).toLong() else 0L).also { gitRequire(it > 0) }
}
internal fun oid(value: String): String = value.also { gitRequire(it.matches(Regex("[a-f0-9]{40}"))) }

internal fun readGitResponse(input: InputStream, limit: Int): String =
    java.io.InputStreamReader(input,Charsets.UTF_8.newDecoder()).use { reader ->
        val content = StringBuilder()
        val buf = CharArray(8192)
        while (true) {
            val size = reader.read(buf)
            if (size < 0) break
            gitRequire(size > 0 && content.length + size <= limit,GitIssue.SIZE)
            content.append(buf,0,size)
        }
        content.toString()
    }

/** Only two trusted origins exist, neither is supplied by a link, repo file, or login response. */
internal class GitHttps private constructor(
    private val host: String,
    private val access: String?,
    private val open: (URL) -> HttpsURLConnection
) : GitTransport {
    companion object {
        private fun openHttps(url: URL) = url.openConnection() as HttpsURLConnection
        fun github(access: String) = GitHttps("api.github.com",access,::openHttps)
        fun broker() = GitHttps(BuildConfig.NOTES_AUTH_HOST,null,::openHttps)
        internal fun testOnly(asBroker: Boolean=false,open: (URL) -> HttpsURLConnection) =
            GitHttps(if (asBroker) "auth.test.invalid" else "api.github.com",null,open)
    }

    override fun request(path: String, post: JSONObject?): GitResponse {
        val github = host == "api.github.com"
        if (!github) gitRequire(host != "notes-auth.invalid" &&
            path in setOf("/v1/start","/v1/exchange","/v1/refresh") && post != null && access == null,GitIssue.BROKER)
        require(path.startsWith('/') && !path.startsWith("//") && '\\' !in path && '#' !in path)
        val url = URL("https://$host$path")
        require(url.host == host && url.userInfo == null && url.port == -1)
        val conn = open(url)
        try {
            conn.connectTimeout = 12000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("Accept",if (github) "application/vnd.github+json" else "application/json")
            conn.setRequestProperty("User-Agent","Notes-Android")
            if (github && path != "/graphql") conn.setRequestProperty("X-GitHub-Api-Version","2022-11-28")
            if (access != null) {
                require(access.isNotBlank() && access.all { it.code in 33..126 })
                conn.setRequestProperty("Authorization","Bearer $access")
            }
            if (post != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type","application/json; charset=utf-8")
                val data = gitBytes(post.toString())
                try {
                    conn.setFixedLengthStreamingMode(data.size)
                    conn.outputStream.use { it.write(data) }
                } finally { data.fill(0) }
            }
            val status = conn.responseCode
            val wait = conn.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(1,86400)
            val limit = when {
                wait != null -> System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(wait)
                conn.getHeaderField("X-RateLimit-Remaining") == "0" ->
                    TimeUnit.SECONDS.toMillis(conn.getHeaderField("X-RateLimit-Reset")?.toLongOrNull() ?: 0)
                else -> 0
            }
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val size = if (github && status == 200) 8 * 1024 * 1024 else 32768
            return GitResponse(status,stream?.use { readGitResponse(it,size) }.orEmpty(),limit)
        } finally { conn.disconnect() }
    }
}
