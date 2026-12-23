package com.example.visuallab.data

import com.google.gson.JsonParser
import java.time.Instant

// Only these protocol labels can reach the UI. No server text or URL is displayed.
internal enum class SessionIssue(val status: Int, val notice: String) {
    ROTATION_COMMITTED(409, "기기 인증 정보를 확인하고 있습니다."),
    GRANT_EXPIRED(401, "저장된 연결이 만료되거나 해제되었습니다. 다시 연결하세요."),
    PROOF_REUSED(401, "이미 교체된 기기 자격입니다. 다시 연결하세요."),
    REVISION_MISMATCH(401, "서버의 연결 기록이 일치하지 않습니다. 다시 연결하세요."),
    SESSION_EXPIRED(401, "세션이 만료되었습니다. 다시 연결하세요."),
    SESSION_UNAVAILABLE(401, "서버에서 기존 세션을 찾을 수 없습니다. 다시 연결하세요."),
    REQUEST_INVALID(401, "인증 요청 형식이 올바르지 않습니다. 다시 연결하세요."),
    META_AUTH(401, "Instagram 인증이 거부되었습니다. 다시 연결하세요."),
    BINDING_MISMATCH(403, "기존 세션과 계정 또는 만료 정보가 다릅니다. 다시 연결하세요."),
    CURSOR_MISMATCH(409, "페이지가 일치하지 않습니다. 첫 페이지부터 다시 불러오세요."),
    PAGE_BUSY(409, "이전 요청을 처리 중입니다. 잠시 후 다시 시도하세요.");

    companion object {
        fun parse(status: Int, label: String?) = entries.firstOrNull { it.status == status && it.name == label }
    }
}

internal suspend fun SessionProof.disconnect(network: LinkTransport) {
    if (deviceKey != null) {
        val raw = network.request("/connection/device", "DELETE", deviceKey, null)
        check(JsonParser.parseString(raw.decodeToString()).asJsonObject.getAsJsonPrimitive("deleted")
            .let { it.isBoolean && it.asBoolean })
        return
    }
    try { network.request("/connection", "DELETE", bearer, null) }
    catch (e: LinkError) {
        if (e.issue != SessionIssue.SESSION_EXPIRED && e.issue != SessionIssue.SESSION_UNAVAILABLE) throw e
    }
}

internal suspend fun SessionProof.resume(network: LinkTransport): RemoteSession {
    if (!expires.isAfter(Instant.now())) throw LinkError(401, issue = SessionIssue.SESSION_EXPIRED)
    val body = """{"accountKey":"$account","deadline":${expires.toEpochMilli()}}"""
    val raw = network.request("/connection/resume", "POST", bearer, body)
    val obj = JsonParser.parseString(raw.decodeToString()).asJsonObject
    if (obj.get("accountKey")?.asString != account.toString() ||
        obj.get("deadline")?.asString != expires.toEpochMilli().toString())
        throw LinkError(403, issue = SessionIssue.BINDING_MISMATCH)
    if (!expires.isAfter(Instant.now())) throw LinkError(401, issue = SessionIssue.SESSION_EXPIRED)
    fun flag(key: String) = obj.getAsJsonPrimitive(key).also { check(it.isBoolean) }.asBoolean
    val images = flag("images")
    return RemoteSession(network, bearer, account, expires,
        obj.getAsJsonPrimitive("username").also { check(it.isString) }.asString.take(64),
        images, images && flag("faces"))
}
