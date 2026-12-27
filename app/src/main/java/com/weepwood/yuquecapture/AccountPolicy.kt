package com.weepwood.yuquecapture

internal class AccountMismatch : IllegalStateException()
internal class VerifyOriginal : IllegalStateException()

internal fun checkedIdentity(existing: String?, bound: Long?, candidate: String, lookup: (String) -> Long): Long {
    require(candidate.isNotBlank() && candidate.all { it.code in 33..126 })
    if (existing != null && bound == null && existing != candidate) throw VerifyOriginal()
    val owner = lookup(candidate)
    check(owner > 0)
    if (bound != null && bound != owner) throw AccountMismatch()
    return owner
}

internal enum class RetryClass(val label: String, val codes: List<Int>) {
    AUTH("账号权限 · 401 / 403",listOf(401,403)),
    ENDPOINT("接口不可用 · 404",listOf(404)),
    LIMIT("请求限流 · 429",listOf(429)),
    CONTENT("内容被拒绝 · 400 / 422",listOf(400,422))
}

internal class OriginalCredentialMissing : IllegalStateException()
internal class QueueChanged : IllegalStateException()

/** A single-account database. Credentials alone never authorize access to an unbound library. */
internal data class LibraryBinding(val owner: Long?, val requiresOriginal: Boolean) {
    init { require(owner == null || (owner > 0 && !requiresOriginal)) }

    fun authorizes(credentialOwner: Long?): Boolean =
        !requiresOriginal && owner != null && owner == credentialOwner

    // An encrypted pre-v9 owner can authorize *checking* a replacement for that same
    // account. It still does not grant network access to the feed or the upload queue.
    fun canRotate(legacyOwner: Long?): Boolean = owner != null || (legacyOwner != null && legacyOwner > 0)

    fun verify(existing: Pair<String,Long?>?, candidate: String, lookup: (String) -> Long): Long {
        if (requiresOriginal && existing == null) throw OriginalCredentialMissing()
        if (owner != null && existing?.second != null && existing.second != owner) throw AccountMismatch()
        return checkedIdentity(existing?.first,owner ?: existing?.second,candidate,lookup)
    }

    // Stable, immutable UUIDs; consent for one pre-connection queue cannot include a later insert.
    fun mayConnect(shown: List<String>, current: List<String>, consent: Boolean): Boolean =
        owner != null || (shown == current && (current.isEmpty() || consent))
}
