package com.example.visuallab.data

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant

internal fun newDeviceSecret() = ByteArray(32).also { SecureRandom().nextBytes(it) }.hex()
internal fun String.digest() = MessageDigest.getInstance("SHA-256").digest(toByteArray()).hex()

internal suspend fun SessionVault.commit(proof: SessionProof) = withContext(Dispatchers.IO) {
    val context = currentCoroutineContext()
    save(proof) { context.ensureActive() }
}

// Write the successor before sending its digest. A response can be lost before
// or after the server commits. Never ask it to reissue a bearer for an old proof.
internal suspend fun SessionVault.renew(network: LinkTransport): RemoteSession {
    var saved = checkNotNull(withContext(Dispatchers.IO) { load() })
    val key = checkNotNull(saved.deviceKey)
    check(!saved.deleting)
    repeat(2) {
        val next = saved.pending ?: newDeviceSecret()
        if (saved.pending == null) commit(SessionProof(saved.bearer, saved.account, saved.expires, key, next))
        val body = """{"accountKey":"${saved.account}","deviceKey":"$key","next":"${next.digest()}"}"""
        val raw = try {
            network.request("/connection/renew", "POST", saved.bearer, body)
        } catch (failure: LinkError) {
            if (failure.issue != SessionIssue.ROTATION_COMMITTED) throw failure
            saved = SessionProof(next, saved.account, saved.expires, key)
            commit(saved)
            return@repeat
        }
        currentCoroutineContext().ensureActive()
        val json = JsonParser.parseString(raw.decodeToString()).asJsonObject
        if (json["accountKey"]?.asString != saved.account.toString())
            throw LinkError(403, issue = SessionIssue.BINDING_MISMATCH)
        val expires = Instant.parse(json["expiresAt"].asString)
        val now = Instant.now()
        check(expires > now && expires <= now.plusSeconds(930))
        val bearer = json["session"].asString.also { check(opaque.matches(it)) }
        fun flag(name: String) = json.getAsJsonPrimitive(name).also { check(it.isBoolean) }.asBoolean
        val images = flag("images")
        val remote = RemoteSession(network, bearer, saved.account, expires,
            json.getAsJsonPrimitive("username").also { check(it.isString) }.asString.take(64),
            images, images && flag("faces"))
        val updated = SessionProof(next, saved.account, expires, key)
        commit(updated)
        remote.device = updated
        return remote
    }
    throw LinkError(409, issue = SessionIssue.PAGE_BUSY)
}
