package com.weepwood.yuquecapture

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Neither access / refresh credentials nor the pending PKCE verifier go into a backup or Intent. */
internal object GitKeys {
    private val lock = Any()
    private fun key(slot: String, create: Boolean): SecretKey = synchronized(lock) {
        val alias = "notes.github.$slot"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(alias,null) as? SecretKey)?.let { return@synchronized it }
        gitRequire(create,GitIssue.LOGIN)
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun seal(slot: String, text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(slot,true))
        cipher.updateAAD(gitBytes("notes-android/github/1/$slot"))
        val bytes = gitBytes(text)
        return try { Base64.getEncoder().encodeToString(cipher.iv+cipher.doFinal(bytes)) }
        finally { bytes.fill(0) }
    }
    fun open(slot: String, text: String): String {
        try {
            val input = Base64.getDecoder().decode(text)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,key(slot,false),GCMParameterSpec(128,input,0,12))
            cipher.updateAAD(gitBytes("notes-android/github/1/$slot"))
            val bytes = cipher.doFinal(input,12,input.size-12)
            return try { bytes.decodeToString(throwOnInvalidSequence=true) } finally { bytes.fill(0) }
        } catch (_: Exception) { throw GitFailure(GitIssue.LOGIN) }
    }
    fun forget(slot: String) = synchronized(lock) {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("notes.github.$slot")
    }
}

private val gitAuthAudience = BuildConfig.NOTES_AUTH_HOST + "/" + BuildConfig.NOTES_APP_SLUG
private val gitCredentialWrites = Any()

internal class GitLogin(context: Context, private val slot: String="pending") {
    private val prefs = context.getSharedPreferences("github_$slot",Context.MODE_PRIVATE)
    companion object { private val lock = Any() }

    fun waiting() = prefs.contains("flow") && prefs.getString("audience",null)==gitAuthAudience &&
        prefs.getLong("until",0)>System.currentTimeMillis()
    fun start(flow: LoginFlow, reconnect: String?=null) = synchronized(lock) {
        require(reconnect==null || gitUuid.matches(reconnect))
        check(prefs.edit().clear().putString("audience",gitAuthAudience).putLong("until",flow.until)
            .putString("reconnect",reconnect).putString("flow",GitKeys.seal(slot,flow.encode())).commit())
    }
    fun read(): LoginFlow = synchronized(lock) {
        gitRequire(waiting(),GitIssue.LOGIN)
        val encoded = prefs.getString("flow",null) ?: throw GitFailure(GitIssue.LOGIN)
        LoginFlow.decode(GitKeys.open(slot,encoded))
    }
    fun completed(flow: LoginFlow, grant: GitGrant) = synchronized(lock) {
        gitRequire(read().session==flow.session,GitIssue.LOGIN)
        val target=prefs.getString("reconnect",null)
        check(prefs.edit().clear().putString("audience",gitAuthAudience).putString("reconnect",target)
            .putString("authorization",GitKeys.seal(slot,grant.encode()))
            .putLong("until",System.currentTimeMillis()+600_000).commit())
    }
    fun candidate(): GitGrant? = synchronized(lock) {
        val sealed = prefs.getString("authorization",null) ?: return null
        if (System.currentTimeMillis()>=prefs.getLong("until",0) || prefs.getString("audience",null)!=gitAuthAudience) {
            clear()
            return null
        }
        GitGrant.decode(GitKeys.open(slot,sealed))
    }
    // The process can die while the user is in the browser. A reconnect must still be
    // restricted to the selected library when the callback creates a brand new Activity.
    fun checkTarget(grant: GitGrant, existing: String?) = synchronized(lock) {
        gitRequire(candidate()?.access==grant.access,GitIssue.LOGIN)
        val target=prefs.getString("reconnect",null)
        gitRequire(target==null || target==existing,GitIssue.CHANGED)
    }
    fun pruneExpired() = synchronized(lock) {
        if (prefs.contains("until") && (prefs.getLong("until",0)<=System.currentTimeMillis() ||
            prefs.getString("audience",null)!=gitAuthAudience)) clear()
    }
    fun clearIfSame(grant: GitGrant) = synchronized(lock) {
        if (candidate()?.access==grant.access) clear()
    }
    fun clear() = synchronized(lock) {
        check(prefs.edit().clear().commit())
        GitKeys.forget(slot)
    }
}

internal fun GitStore.install(preview: GitPreview, grant: GitGrant) = synchronized(gitCredentialWrites) {
    val repo = preview.repo
    gitRequire((repo.installation!=0L)==grant.isApp,GitIssue.CONSENT)
    val sealed = GitKeys.seal(library,grant.encode())
    transaction {
        val old = binding()
        if (old!=null) {
            gitRequire(old.owner.id==repo.owner.id && old.repository==repo.repository && old.node==repo.node &&
                old.ref==repo.ref && old.branch==repo.branch,GitIssue.CHANGED)
            val existing = preview.tree.marker
            // Another device may have won initialization. Only an explicit reconnect, before
            // the first verified baseline and with no uncertain POST, can adopt its marker.
            val starting = get("initial")!=null && get("head")==null && get("batch")==null
            if (starting && existing!=null) put("vault",existing)
            gitRequire(existing==get("vault") || existing==null && get("initial")!=null,GitIssue.CHANGED)
        } else {
            gitRequire(get("local")==null && records().isEmpty(),GitIssue.CHANGED)
            put("vault",preview.tree.marker ?: newGitId())
        }
        if (preview.tree.marker==null) put("initial",preview.tree.head)
        else put("initial",null)
        put("binding",repo.encode())
        put("retryAt",null)
        put("issuer",if (grant.isApp) gitAuthAudience else null)
        put("credential",sealed)
        put("epoch",newGitId())
        put("refreshing",null)
        put("paused",null)
        put("problem",null)
    }
}

internal fun GitStore.authorize(epoch: String, oauth: GitOAuth = GitOAuth(), force: Boolean = false,
                                clock: () -> Long = System::currentTimeMillis): GitGrant {
    guard(epoch)
    gitRequire(get("refreshing")==null,GitIssue.LOGIN)
    val sealed = get("credential") ?: throw GitFailure(GitIssue.LOGIN)
    val grant = GitGrant.decode(GitKeys.open(library,sealed))
    val repo = binding() ?: throw GitFailure(GitIssue.LOGIN)
    // Configuration may change when installing a new build over an existing vault.
    gitRequire(grant.isApp == (repo.installation!=0L) &&
        (!grant.isApp || get("issuer")==gitAuthAudience),GitIssue.LOGIN)
    if (!force && grant.expires > clock()+120000) return grant
    gitRequire(grant.isApp,GitIssue.LOGIN)
    transaction {
        guard(epoch)
        gitRequire(get("credential")==sealed && get("refreshing")==null,GitIssue.LOGIN)
        put("refreshing",epoch)
    }
    // The previous pair may have been invalidated even when the response is lost.
    val next = try { oauth.refresh(grant) } catch (_: Exception) { throw GitFailure(GitIssue.LOGIN) }
    transaction {
        guard(epoch)
        gitRequire(get("credential")==sealed && get("refreshing")==epoch,GitIssue.LOGIN)
        put("credential",GitKeys.seal(library,next.encode()))
        put("refreshing",null)
    }
    return next
}

internal fun GitStore.pause(disconnect: Boolean) = synchronized(gitCredentialWrites) {
    transaction {
        put("paused","1")
        put("epoch",newGitId())
        if (disconnect) {
            put("credential",null)
            put("issuer",null)
            put("refreshing",null)
            put("problem",null)
        }
    }
    if (disconnect) GitKeys.forget(library)
}
