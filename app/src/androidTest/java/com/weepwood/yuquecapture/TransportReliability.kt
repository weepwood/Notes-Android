package com.weepwood.yuquecapture

import android.content.Context
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import okhttp3.Protocol
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject

/** Real Android HTTPS stack. Only this client trusts the ephemeral loopback certificate. */
internal fun withServer(test: MockWebServer.(YuqueApi) -> Unit) {
    val host = "127.0.0.1"
    val cert = HeldCertificate.Builder().addSubjectAlternativeName(host).build()
    val serverTls = HandshakeCertificates.Builder().heldCertificate(cert).build()
    val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
    MockWebServer().use { server ->
        server.protocols = listOf(Protocol.HTTP_1_1)
        server.useHttps(serverTls.sslSocketFactory(), false)
        server.start(InetAddress.getByName(host), 0)
        val client = YuqueApi { path ->
            (URL("https://$host:${server.port}/api/v2$path").openConnection(Proxy.NO_PROXY)
                as HttpsURLConnection).apply { sslSocketFactory = clientTls.sslSocketFactory() }
        }
        server.test(client)
    }
}

internal fun MockWebServer.received(method: String, path: String, body: String? = null) {
    val request = checkNotNull(takeRequest(2, TimeUnit.SECONDS))
    check(request.method == method && request.path == "/api/v2$path")
    check(request.getHeader("X-Auth-Token") == null)
    if (body != null) check(JSONObject(request.body.readUtf8()).getString("body") == body)
}

internal fun postAndRecovery(ctx: Context) = withServer { api ->
    // Simulate app exit after local commit but before WorkManager is enqueued.
    val body = "断线前的正文 📝\n第二行"
    Store(ctx).use { it.add("first",body) }
    enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
    // A replay by either HTTP or the drain would get a plausible *second* success.
    enqueue(MockResponse().setBody("""{"success":true,"data":{"id":42}}"""))
    Store(ctx).use { store ->
        store.recoverInterrupted()
        SyncDrain.run(store, { text ->
            check(store.find("first")?.state == "sending")
            api.create(text)
        }, { false }, 20)
        check(store.find("first")?.state == "uncertain")
    }
    received("POST","/notes",body)
    Store(ctx).use { store ->
        store.recoverInterrupted()
        SyncDrain.run(store,api::create,{ false },20)
        check(store.find("first")?.body == body && !store.hasPending())
        check(requestCount == 1)
        store.add("second","later")
        SyncDrain.run(store,api::create,{ false },20)
        check(store.find("second")?.remoteId == 42L && store.find("first")?.state == "uncertain")
    }
    received("POST","/notes","later")
    check(requestCount == 2)
}

internal fun rejectionAndResume(ctx: Context) = withServer { api ->
    for ((code, reason) in listOf(401 to RetryClass.AUTH, 429 to RetryClass.LIMIT)) {
        val id = "note-$code"
        val before = requestCount
        enqueue(MockResponse().setResponseCode(code))
        enqueue(MockResponse().setBody("""{"success":true,"data":{"id":$code}}"""))
        Store(ctx).use { store ->
            store.add(id,id)
            SyncDrain.run(store,api::create,{ false },20)
            check(store.pausedCodes() == setOf(code) && store.find(id)?.state == "blocked")
            check(store.retryBlocked(RetryClass.CONTENT) == 0)
        }
        Store(ctx).use { store ->
            SyncDrain.run(store,api::create,{ false },20)
            check(requestCount == before + 1)
            check(store.retryBlocked(reason) == 1 && !store.queuePaused())
            SyncDrain.run(store,api::create,{ false },20)
            check(store.find(id)?.remoteId == code.toLong())
        }
        repeat(2) { received("POST","/notes",id) }
        check(requestCount == before + 2)
    }
}

internal fun readOnlyReceipt(ctx: Context) = withServer { api ->
    val timestamp = Instant.now()
    enqueue(MockResponse().setBody("""{"data":{"slug":"test-receipt"}}"""))
    enqueue(MockResponse().setBody("""{"data":{"notes":[{"id":4,"slug":"other"}],"has_more":true}}"""))
    enqueue(MockResponse().setBody("""{"data":{"notes":[{"id":9,"slug":"test-receipt"}],"has_more":false}}"""))
    enqueue(MockResponse().setBody("""{"data":{"id":9,"slug":"test-receipt","created_at":"$timestamp",
        "content":{"format":"markdown","source":"sample"}}}"""))
    Store(ctx).use { store ->
        store.add("slug","sample")
        SyncDrain.run(store,api::create,{ false },20)
        check(store.find("slug")?.remoteId == 9L)
    }
    received("POST","/notes","sample")
    received("GET",notesPagePath(0))
    received("GET",notesPagePath(1))
    received("GET","/notes/9")
    check(requestCount == 4)
}

internal fun invalidRead() = withServer { api ->
    // A false success flag can accompany a 200 status and a syntactically valid empty list.
    enqueue(MockResponse().setBody("""{"success":false,"data":{"notes":[],"has_more":false}}"""))
    enqueue(MockResponse().setBody("""{"data":{"success":false,"id":7,"deleted_at":null}}"""))
    enqueue(MockResponse().setBody("""{"success":"false","data":{"id":7,"content":{"source":"copy"}}}"""))
    val listRejected = runCatching { api.list() }.isFailure
    val presence = api.presence(7)
    val review = runCatching { api.review(7) }.getOrNull()
    check(listRejected && presence == RemotePresence.UNKNOWN && review == null)
}

internal fun invalidAcknowledgment(ctx: Context) = withServer { api ->
    val responses = listOf(
        MockResponse().setBody("""{"success":true,"data":{"id":123}}trailing"""),
        MockResponse().setBody("""{"success":true,"data":{"success":"false","id":123}}"""),
        MockResponse().setBody("""{"success":true,"data":{"id":123,"note_id":123.5}}"""),
        MockResponse().setResponseCode(307).addHeader("Location",url("/never")),
        MockResponse().setResponseCode(503),
        MockResponse().setBody("""{"success":true,"data":{"id":123}}""")
            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
    )
    responses.forEach { enqueue(it) }
    enqueue(MockResponse().setResponseCode(500))
    Store(ctx).use { store ->
        for (i in responses.indices) {
            val id = "sample-$i"
            store.add(id,id)
            repeat(2) { SyncDrain.run(store,api::create,{ false },20) }
            check(store.find(id)?.let { it.state == "uncertain" && it.remoteId == null } == true)
            received("POST","/notes",id)
            check(requestCount == i + 1)
        }
    }
}
