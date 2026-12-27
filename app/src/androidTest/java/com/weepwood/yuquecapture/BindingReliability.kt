package com.weepwood.yuquecapture

import android.content.Context
import java.security.KeyStore
import java.util.UUID
import okhttp3.mockwebserver.MockResponse

/** Isolated DB, preference file and a unique, temporary Android Keystore alias.
 * Nobody receives the synthetic credentials, including the loopback HTTP server.
 */
internal fun bindingAndRotation(ctx: Context) = withServer { api ->
    val alias = "notes_fixture_" + UUID.randomUUID()
    val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    check(!keys.containsAlias(alias))
    try {
        val original = UUID.randomUUID().toString()
        val replacement = UUID.randomUUID().toString()
        fun open() = TokenVault(ctx,alias,api)
        fun identity(id: Int) {
            enqueue(MockResponse().setBody("""{"success":true,"data":{"id":$id}}"""))
        }
        fun verified(value: String): TokenVault.VerifiedConnection {
            identity(17)
            enqueue(MockResponse().setBody("""{"data":{"notes":[],"has_more":false}}"""))
            val result = open().verify(value)
            received("GET","/user")
            received("GET",notesPagePath(0))
            check(result.owner == 17L && !result.sealedCredential.contains(value))
            return result
        }
        val vault = open()
        check(vault.read() == null && !keys.containsAlias(alias))
        Store(ctx).use { it.add("first","pending") }
        val stale = verified(original)
        check(runCatching { vault.activate(stale,false) }.exceptionOrNull() is QueueChanged)
        Store(ctx).use { it.add("later","new arrival") }
        check(runCatching { vault.activate(stale,true) }.exceptionOrNull() is QueueChanged)
        check(vault.read() == null)
        vault.activate(verified(original),true)
        check(open().read() == original && open().status().bound)

        // Binding a different user must stop after the identity probe.
        identity(99)
        check(runCatching { vault.verify(replacement) }.exceptionOrNull() is AccountMismatch)
        received("GET","/user")
        check(open().read() == original)
        identity(17)
        enqueue(MockResponse().setResponseCode(403))
        check((runCatching { vault.verify(replacement) }.exceptionOrNull() as? YuqueReadFailure)?.code == 403)
        received("GET","/user")
        received("GET",notesPagePath(0))
        check(open().read() == original)

        val sameOwner = verified(replacement)
        check(open().read() == original)
        vault.activate(sameOwner,false)
        check(open().read() == replacement)
        check(runCatching { vault.activate(sameOwner,false) }.isFailure)
        check(Store(ctx).use { it.accountSnapshot().cipher } == sameOwner.sealedCredential)

        // Simulate loss of this test-only key. Reads do not generate a new key. The
        // stored account ID can still authorize an explicitly checked replacement.
        keys.deleteEntry(alias)
        check(runCatching { open().read() }.exceptionOrNull() is OriginalCredentialMissing)
        check(!keys.containsAlias(alias))
        val recovered = verified(original)
        vault.activate(recovered,false)
        check(open().read() == original)
        Store(ctx).use { store ->
            check(store.list().size == 2 && store.list().all { it.state == "pending" })
            check(store.accountSnapshot().binding.owner == 17L)
        }
        check(requestCount == 11)
    } finally {
        if (keys.containsAlias(alias)) keys.deleteEntry(alias)
    }
}
