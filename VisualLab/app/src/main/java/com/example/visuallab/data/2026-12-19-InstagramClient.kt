package com.example.visuallab.data

import android.net.Uri
import com.example.visuallab.BuildConfig
import com.example.visuallab.data.source.SnapshotIssue
import com.example.visuallab.data.source.SnapshotV1
import com.example.visuallab.data.source.Transport
import com.example.visuallab.data.source.requireSnapshot
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

internal class LinkError(val status: Int, val diagnostic: String? = null, val issue: SessionIssue? = null) : IOException()

private val diagnosticId = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

internal fun readDiagnostic(bytes: ByteArray): Pair<String, String>? = runCatching {
    val obj = JsonParser.parseString(bytes.decodeToString()).asJsonObject.getAsJsonObject("diagnostic")
    val id = obj["id"].asString.takeIf(diagnosticId::matches) ?: return null
    val fields = buildList {
        fun label(key: String, vararg allowed: String) {
            val value = obj[key]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            if (value in allowed) add("$key=$value")
        }
        fun number(key: String, range: IntRange) {
            val value = obj[key]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asString?.toIntOrNull()
            if (value != null && value in range) add("$key=$value")
        }
        label("callback", "VERIFIED")
        label("stage", "CODE_EXCHANGE", "BUSINESS_CHECK", "ACCOUNT_CHECK", "SESSION_FINISH")
        label("kind", "META_NETWORK", "META_REDIRECT", "META_API", "META_DENIED", "WORKER_CONFIG",
            "WORKER_RESPONSE", "WORKER_BODY", "WORKER_JSON", "WORKER_SESSION", "TOKEN_MISSING",
            "BUSINESS_MISMATCH", "ACCOUNT_MISMATCH", "INVALID_ID", "OK")
        for (prefix in listOf("business", "ig")) {
            label(prefix + "Type", "MISSING", "NULL", "STRING", "NUMBER", "ARRAY", "BOOLEAN", "OBJECT")
            label(prefix + "Check", "MATCH", "MISMATCH", "INVALID", "NO_SOURCE")
        }
        label("accounts", "INVALID", "EMPTY", "MULTIPLE", "PAGED", "ONE")
        number("http", 100..599)
        number("code", 0..Int.MAX_VALUE)
        number("subcode", 0..Int.MAX_VALUE)
        label("content", "JSON", "JAVASCRIPT", "HTML", "TEXT", "OTHER", "ABSENT")
        for (flag in listOf("parsed", "tokenReceived")) {
            val value = obj[flag]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
            if (value != null) add("$flag=${if (value.asBoolean) 1 else 0}")
        }
        label("ticket", "AUTH", "ERROR")
        label("verifier", "VERIFIED")
        label("session", "ISSUED", "NOT_ISSUED")
    }
    id to fields.joinToString(" · ")
}.getOrNull()
internal fun interface LinkTransport {
    suspend fun request(path: String, method: String, bearer: String?, body: String?): ByteArray
}

internal class WorkerTransport : LinkTransport {
    data class PageResponse(val bytes: ByteArray, val next: String?, val timing: String?)

    override suspend fun request(path: String, method: String, bearer: String?, body: String?): ByteArray =
        requestResponse(path,method,bearer,body).bytes

    suspend fun requestPage(path: String, bearer: String): PageResponse =
        requestResponse(path,"GET",bearer,null)

    private suspend fun requestResponse(path: String, method: String, bearer: String?, body: String?) =
        withContext(Dispatchers.IO) {
            val measuring = path.substringBefore('?') == "/v1/snapshot"
            val started = android.os.SystemClock.elapsedRealtime()
            check(!BuildConfig.LINK_HOST.endsWith(".invalid"))
            val connection = URL("https://${BuildConfig.LINK_HOST}$path").openConnection() as HttpsURLConnection
            try {
                connection.apply {
                    instanceFollowRedirects = false
                    useCaches = false
                    connectTimeout = 10000
                    readTimeout = if (measuring) 90000 else 30000
                    requestMethod = method
                    setRequestProperty("Cache-Control", "no-store")
                    if (bearer != null) setRequestProperty("Authorization", "Bearer $bearer")
                    if (body != null) {
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setFixedLengthStreamingMode(body.length)
                        outputStream.use { it.write(body.toByteArray()) }
                    }
                }
                val status = connection.responseCode
                if (status != 200 && !(measuring && status == 204)) {
                    val diagnostic = if (path == "/auth/finish" &&
                        connection.contentType?.substringBefore(';') == "application/json") {
                        runCatching {
                            connection.errorStream?.use { stream ->
                                val body = ByteArray(1025)
                                var size = 0
                                while (size < body.size) {
                                    val count = stream.read(body, size, body.size - size)
                                    if (count < 0) break
                                    size += count
                                }
                                if (size <= 1024) readDiagnostic(body.copyOf(size)) else null
                            }
                        }.getOrNull()
                    } else null
                    throw LinkError(status, diagnostic?.let { (id, fields) -> "$id · $fields" },
                        SessionIssue.parse(status, connection.getHeaderField("X-VL-Issue")))
                }
                val image = path.startsWith("/v1/image/")
                val snapshot = measuring
                val type = connection.contentType?.substringBefore(';')
                val expectedType = if (image) type in listOf("image/jpeg","image/png","image/webp") else type == "application/json"
                if (snapshot) requireSnapshot(status == 204 || expectedType, SnapshotIssue.CONTENT_TYPE) else check(expectedType)
                val max = if (image) 8*1024*1024 else 1024*1024
                connection.inputStream.use { stream ->
                    val buffer = ByteArray(8192)
                    val out = ByteArrayOutputStream()
                    while (true) {
                        ensureActive()
                        val n = stream.read(buffer)
                        if (n < 0) break
                        val withinLimit = out.size() + n <= max
                        if (snapshot) requireSnapshot(withinLimit, SnapshotIssue.SIZE) else check(withinLimit)
                        out.write(buffer, 0, n)
                    }
                    if (measuring) {
                        fun measured(name: String, range: IntRange) =
                            connection.getHeaderField(name)?.toIntOrNull()?.takeIf { it in range }
                        val elapsed = android.os.SystemClock.elapsedRealtime() - started
                        val server = measured("X-VL-Collect-Ms", 0..900_000)
                        val graph = measured("X-VL-Graph-Requests", 0..45)
                        val session = measured("X-VL-Session-Requests", 1..160)
                        val timing = "APP_MS=$elapsed" + if (server != null && graph != null && session != null)
                            " · WORKER_MS=$server · GRAPH_REQ=$graph · SESSION_REQ=$session" else ""
                        val nextCursor = connection.getHeaderField("X-VL-Next")?.takeUnless { it == "end" }
                        requireSnapshot(nextCursor == null || pageCursor.matches(nextCursor))
                        PageResponse(out.toByteArray(), nextCursor, timing)
                    } else PageResponse(out.toByteArray(), null, null)
                }
            } finally { connection.disconnect() }
        }
}

internal val opaque = Regex("[a-f0-9]{64}")
private val pageCursor = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
internal fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }

internal class LoginAttempt(private val network: LinkTransport, private val host: String) {
    private val verifier = ByteArray(32).also { SecureRandom().nextBytes(it) }.hex()
    private val challenge = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()).hex()
    private var consumed = false
    var diagnostic: String? = null
        private set
    var attemptId: String? = null
        private set

    suspend fun entry(): Uri {
        val raw = network.request("/auth/start","POST",null,"""{"challenge":"$challenge"}""")
        val obj = JsonParser.parseString(raw.decodeToString()).asJsonObject
        attemptId = obj["diagnosticId"]?.asString?.takeIf(diagnosticId::matches)
        val id = obj["entry"].asString
        check(opaque.matches(id))
        return Uri.parse("https://$host/auth/browser?entry=$id")
    }

    fun isReturnAddress(uri: Uri): Boolean =
        uri.scheme == "https" && uri.encodedAuthority == host && uri.encodedPath == "/app/complete"

    fun ticket(uri: Uri): String? {
        if (consumed || !isReturnAddress(uri)) return null
        // Compare the raw marker so percent-encoded aliases and arbitrary fragments fail closed.
        val fragment = uri.encodedFragment
        if (fragment != null && fragment != "_=_") return null
        val ticket = uri.encodedQuery?.removePrefix("ticket=") ?: return null
        if (!opaque.matches(ticket) || uri.encodedQuery != "ticket=$ticket") return null
        consumed = true
        return ticket
    }

    suspend fun finish(ticket: String, remember: Boolean = false): RemoteSession {
        require(consumed && opaque.matches(ticket))
        val key = if (remember) newDeviceSecret() else null
        val credential = if (remember) newDeviceSecret() else null
        val extra = if (credential == null) "" else ""","deviceKey":"$key","head":"${credential.digest()}""""
        val raw = try {
            network.request("/auth/finish","POST",null,"""{"ticket":"$ticket","verifier":"$verifier"$extra}""")
        } catch (error: LinkError) {
            diagnostic = error.diagnostic?.takeIf { attemptId != null && it.substringBefore(" · ") == attemptId }
            throw error
        }
        diagnostic = readDiagnostic(raw)?.takeIf { it.first == attemptId }?.let { (id, fields) -> "$id · $fields" }
        val obj = JsonParser.parseString(raw.decodeToString()).asJsonObject
        return RemoteSession(network, obj["session"].asString.also { check(opaque.matches(it)) },
            UUID.fromString(obj["accountKey"].asString), Instant.parse(obj["expiresAt"].asString),
            obj["username"].asString.take(64), obj["images"].asBoolean, obj["faces"].asBoolean).also { session ->
            if (obj.get("remembered")?.asBoolean == true)
                session.device = SessionProof(checkNotNull(credential), session.account, session.expires, checkNotNull(key))
        }
    }
}

internal class RemoteSession(
    private val network: LinkTransport, private val bearer: String, val account: UUID, val expires: Instant,
    val username: String, val images: Boolean, val faces: Boolean
) {
    var device: SessionProof? = null
    fun proof() = device ?: SessionProof(bearer, account, expires)
    // ViewModel recreation in the same process keeps the repository and its cursor.
    var cursor: String? = null
    var pages: Int = 0

    data class Page(val snapshot: SnapshotV1?, val next: String?, val timing: String?)

    suspend fun snapshot(repo: InsightRepository, cursor: String?) = withContext(Dispatchers.IO) {
        require(cursor == null || pageCursor.matches(cursor))
        val path = if (cursor == null) "/v1/snapshot" else "/v1/snapshot?cursor=$cursor"
        val response = (network as? WorkerTransport)?.requestPage(path,bearer)
            ?: WorkerTransport.PageResponse(network.request(path,"GET",bearer,null),null,null)
        val data = response.bytes.takeIf { it.isNotEmpty() }?.let { repo.read(it.inputStream(), Transport.OAUTH) }
        if (data != null) {
            requireSnapshot(data.accountKey == account, SnapshotIssue.SESSION_ACCOUNT)
            requireSnapshot(data.expiresAt == expires, SnapshotIssue.SESSION_EXPIRY)
        }
        requireSnapshot(cursor == null || response.next != cursor)
        Page(data, response.next, response.timing)
    }

    suspend fun image(id: UUID): ByteArray {
        if (!images || expires <= Instant.now()) throw LinkError(401)
        return network.request("/v1/image/$id","GET",bearer,null)
    }

    suspend fun disconnect() {
        proof().disconnect(network)
    }
}
