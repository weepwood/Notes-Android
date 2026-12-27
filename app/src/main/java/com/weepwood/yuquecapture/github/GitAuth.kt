package com.weepwood.yuquecapture

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

internal class GitGrant(val access: String, val refresh: String?, val expires: Long, val renewableUntil: Long) {
    init {
        gitRequire(validGitCredential(access) && (refresh == null || validGitCredential(refresh)),GitIssue.LOGIN)
    }
    val isApp get() = refresh != null
    fun encode() = JSONObject().put("token",access).put("refresh",refresh ?: "")
        .put("expires",expires).put("renew",renewableUntil).toString()
    companion object {
        fun personal(input: String) = GitGrant(input,null,Long.MAX_VALUE,Long.MAX_VALUE)
        fun decode(text: String) = JSONObject(text).run {
            GitGrant(string("token"),getString("refresh").ifEmpty { null },getLong("expires"),getLong("renew"))
        }
    }
}
internal fun validGitCredential(s: String) = s.length in 8..2048 && s.all { it.code in 33..126 }
internal class LoginFlow(val session: String, val verifier: String, val until: Long, val browser: String) {
    fun encode() = JSONObject().put("session",session).put("verifier",verifier).put("until",until).toString()
    companion object {
        fun decode(value: String) = JSONObject(value).run {
            LoginFlow(string("session"),string("verifier"),getLong("until"),"")
        }
    }
}

internal class GitOAuth(private val transport: GitTransport = GitHttps.broker(),
                        private val now: () -> Long = System::currentTimeMillis) {
    private val handle = Regex("[A-Za-z0-9_-]{43}")
    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun start(): LoginFlow {
        val verifier = encode(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val challenge = encode(MessageDigest.getInstance("SHA-256").digest(gitBytes(verifier)))
        val reply = transport.request("/v1/start",JSONObject().put("challenge",challenge)).json()
        val session = reply.string("session")
        val open = reply.string("open")
        gitRequire(handle.matches(open) && handle.matches(session))
        return LoginFlow(session,verifier,now()+600_000,"https://${BuildConfig.NOTES_AUTH_HOST}/oauth/begin?open=$open")
    }
    fun exchange(flow: LoginFlow, value: String): GitGrant {
        gitRequire(now() < flow.until,GitIssue.LOGIN)
        val field = when {
            handle.matches(value) -> "ticket"
            value.matches(Regex("[0-9]{8}")) -> "pin"
            else -> throw GitFailure(GitIssue.PIN)
        }
        val request = JSONObject().put("session",flow.session).put("verifier",flow.verifier).put(field,value)
        val reply = transport.request("/v1/exchange",request)
        if (reply.status == 403 || reply.status == 400) throw GitFailure(GitIssue.PIN)
        return grant(reply.json())
    }
    fun refresh(previous: GitGrant): GitGrant {
        gitRequire(previous.isApp && previous.renewableUntil > now(),GitIssue.LOGIN)
        val request = JSONObject().put("refresh_token",previous.refresh)
        return grant(transport.request("/v1/refresh",request).json())
    }
    private fun grant(reply: JSONObject): GitGrant {
        val seconds = reply.positive("expires_in")
        val renewal = reply.positive("refresh_token_expires_in")
        gitRequire(seconds in 1..31_536_000 && renewal in 1..63_072_000,GitIssue.LOGIN)
        return GitGrant(reply.string("access_token"),reply.string("refresh_token"),now()+seconds*1000,now()+renewal*1000)
    }
}
