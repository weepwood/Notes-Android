package com.weepwood.yuquecapture

internal fun YuqueApi.accountIdentity(): Long {
    val data = getData("/user",limit = 262_144)
    return checkNotNull(strictRemoteId(data.opt("id")))
}
