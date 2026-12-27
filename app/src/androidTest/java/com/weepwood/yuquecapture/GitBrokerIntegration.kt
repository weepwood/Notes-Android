package com.weepwood.yuquecapture

import android.content.Context
import android.net.Uri
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import okhttp3.tls.HandshakeCertificates

/** scripts/test-github-login.sh creates an ephemeral loopback certificate and a synthetic issuer. */
internal fun testBroker(ctx: Context, port: Int, cert: String) {
    require(port in 1024..65535)
    val x509=CertificateFactory.getInstance("X.509")
        .generateCertificate(Base64.getDecoder().decode(cert).inputStream()) as X509Certificate
    val tls=HandshakeCertificates.Builder().addTrustedCertificate(x509).build()
    fun open(file: String) = (URL("https://127.0.0.1:$port$file").openConnection(Proxy.NO_PROXY) as HttpsURLConnection)
        .apply {
            sslSocketFactory=tls.sslSocketFactory()
            instanceFollowRedirects=false
            connectTimeout=5000
            readTimeout=8000
            useCaches=false
        }
    val auth=GitOAuth(GitHttps.testOnly(asBroker=true) { url ->
        check(url.host=="auth.test.invalid")
        open(url.file)
    })
    val slot="test-"+newGitId()
    val login=GitLogin(ctx,slot)
    try {
        for (byPin in listOf(false,true)) {
            val flow=auth.start()
            val target=if (byPin) newGitId() else null
            login.start(flow,target)
            check(login.waiting() && login.read().verifier==flow.verifier)
            val begin=open(URL(flow.browser).file)
            val location: Uri
            val cookie: String
            try {
                check(begin.responseCode==302)
                location=Uri.parse(begin.getHeaderField("Location"))
                cookie=begin.getHeaderField("Set-Cookie").substringBefore(';')
                check(location.host=="github.com" && location.scheme=="https" && location.path=="/login/oauth/authorize")
                check(location.getQueryParameter("redirect_uri")=="https://auth.test.invalid/oauth/callback")
                check(location.getQueryParameter("scope")=="offline_access")
                val challenge=Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(gitBytes(flow.verifier)))
                check(location.getQueryParameter("code_challenge")==challenge)
                check(location.getQueryParameter("code_challenge_method")=="S256")
            } finally { begin.disconnect() }
            val state=checkNotNull(location.getQueryParameter("state"))
            val callback=open("/oauth/callback?state=$state&code=${newGitId()}")
            val html=try {
                callback.setRequestProperty("Cookie",cookie)
                check(callback.responseCode==200)
                readGitResponse(callback.inputStream,8192)
            } finally { callback.disconnect() }
            val handoff=if (byPin) Regex(""">([0-9]{8})</b>""").find(html)!!.groupValues[1]
                else Regex("""/android/complete\?ticket=([\w-]{43})""").find(html)!!.groupValues[1]
            val restored=GitLogin(ctx,slot).read()
            val first=auth.exchange(restored,handoff)
            check(first.isApp && first.expires>System.currentTimeMillis())
            login.completed(restored,first)
            val fresh=GitLogin(ctx,slot)
            fresh.pruneExpired()
            fresh.checkTarget(first,target)
            if (byPin) assertIssue(GitIssue.CHANGED) { fresh.checkTarget(first,null) }
            check(!login.waiting() && login.candidate()?.access==first.access)
            assertIssue(GitIssue.PIN) { auth.exchange(restored,handoff) }
            val second=auth.refresh(first)
            check(second.isApp && second.access!=first.access && second.refresh!=first.refresh)
            assertIssue(GitIssue.LOGIN) { auth.refresh(first) }
            login.clearIfSame(GitGrant.personal(newGitId()))
            check(login.candidate()?.access==first.access)
            login.clearIfSame(first)
            assertIssue(GitIssue.LOGIN) { fresh.checkTarget(first,target) }
            check(!login.waiting() && login.candidate()==null)
        }
        val first=auth.start()
        val second=auth.start()
        login.start(first)
        login.start(second)
        assertIssue(GitIssue.LOGIN) { login.completed(first,GitGrant.personal(newGitId())) }
        check(login.read().session==second.session)
    } finally { login.clear() }
}
