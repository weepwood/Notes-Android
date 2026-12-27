package com.weepwood.yuquecapture

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class TokenVault internal constructor(
    context: Context,
    private val keyAlias: String,
    private val verificationClient: YuqueApi?
) {
    constructor(context: Context) : this(context,"yuque_token",null)
    private companion object { val keyLock = Any() }
    private val app = context.applicationContext
    private val prefs = context.getSharedPreferences("credentials",Context.MODE_PRIVATE)
    private fun key(create: Boolean): SecretKey = synchronized(keyLock) {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(keyAlias,null) as? SecretKey)?.let { return@synchronized it }
        // A read must not create a replacement key that cannot decrypt the stored value.
        if (!create) throw OriginalCredentialMissing()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(keyAlias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    internal class Status(val bound: Boolean, val hasLegacy: Boolean, val needsOriginal: Boolean, val canRotate: Boolean)

    internal class VerifiedConnection(
        val previous: StoredAccount,
        val owner: Long,
        val sealedCredential: String,
        val legacyCipher: String?
    )

    internal fun status(): Status {
        val stored = Store(app).use { it.accountSnapshot() }
        val binding = stored.binding
        val legacy = if (binding.owner == null) prefs.getString("cipher",null) else null
        val legacyOwner = legacy?.let { decrypt(it).second }
        return Status(binding.owner != null,legacy != null,binding.requiresOriginal,binding.canRotate(legacyOwner))
    }

    /** Network callers must never get a pre-migration credential or an unbound token. */
    fun read(): String? {
        val stored = Store(app).use { it.accountSnapshot() }
        if (stored.binding.owner == null) return null
        val credential = decrypt(stored.cipher ?: return null)
        return credential.first.takeIf { stored.binding.authorizes(credential.second) }
    }

    /** Only an explicit verification from settings may use the original legacy credential. */
    internal fun verify(input: String): VerifiedConnection {
        val previous = Store(app).use { it.accountSnapshot(includePending=true) }
        val legacy = if (previous.binding.owner == null) prefs.getString("cipher",null) else null
        if (previous.binding.requiresOriginal && legacy == null) throw OriginalCredentialMissing()
        val old = when {
            legacy != null -> decrypt(legacy)
            input.isBlank() -> previous.cipher?.let(::decrypt)
            // The database owner remains authoritative even if an old key can no longer decrypt.
            else -> null
        }
        val candidate = input.ifBlank { checkNotNull(old).first }
        // A synthetic verification client gets no credential. The regular client always
        // uses the app's fixed HTTPS endpoint for both identity and permission checks.
        val client = verificationClient ?: YuqueApi(candidate)
        val owner = previous.binding.verify(old,candidate) { client.accountIdentity() }
        client.list()
        val encrypted = if (previous.cipher != null && old?.first == candidate &&
            previous.binding.authorizes(old.second)) previous.cipher else seal(candidate,owner)
        return VerifiedConnection(previous,owner,encrypted,legacy)
    }

    /** Invoked under the worker gate after any user decision, never while waiting on HTTP. */
    internal fun activate(proof: VerifiedConnection, consent: Boolean) {
        SyncWorker.withQueueLock {
            check(decrypt(proof.sealedCredential).second == proof.owner)
            if (proof.previous.binding.owner == null)
                check(prefs.getString("cipher",null) == proof.legacyCipher)
            Store(app).use {
                it.activateAccount(proof.previous,proof.owner,proof.sealedCredential,proof.legacyCipher != null,consent)
            }
            // This is cleanup, not part of authorization: v9 always ignores the old slot once bound.
            if (proof.legacyCipher != null) prefs.edit().remove("cipher").apply()
        }
    }

    private fun decrypt(value: String): Pair<String,Long?> {
        val parts = value.split(":")
        check(parts.size == 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(create=false),GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)))
        val decoded = cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP))
        val plain = try { String(decoded,Charsets.UTF_8) } finally { decoded.fill(0) }
        if (!plain.contains('\n')) return plain to null
        val owner = checkNotNull(strictRemoteId(plain.substringBefore('\n')))
        return plain.substringAfter('\n') to owner
    }

    private fun seal(token: String, owner: Long): String {
        require(owner > 0)
        require(token.isNotBlank() && token.all { it.code in 33..126 })
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(create=true))
        val payload = (owner.toString() + "\n" + token).toByteArray(Charsets.UTF_8)
        return try {
            Base64.encodeToString(cipher.iv,Base64.NO_WRAP) + ":" +
                Base64.encodeToString(cipher.doFinal(payload),Base64.NO_WRAP)
        } finally { payload.fill(0) }
    }
}
