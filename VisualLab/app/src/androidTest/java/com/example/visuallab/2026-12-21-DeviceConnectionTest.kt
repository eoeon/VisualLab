package com.example.visuallab

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.visuallab.data.*
import com.example.visuallab.ui.source.InstagramLink
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DeviceConnectionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val host = "studio.example"
    private val vault = SessionVault(instrumentation.targetContext, host, "device-fixture")
    private val sample = instrumentation.context.assets.open("2026-12-19-synthetic-worker.json")
        .bufferedReader().use { JsonParser.parseString(it.readText()).asJsonObject }
    private val account = UUID.fromString(sample["accountKey"].asString)
    private fun scope() = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private fun credential() = SessionProof(newDeviceSecret(),account,Instant.now().minusSeconds(2),newDeviceSecret())

    // Run the two phases in separate processes, optionally replacing the APK in between.
    @Test fun sameSignatureUpgrade() = runBlocking<Unit> {
        val phase = InstrumentationRegistry.getArguments().getString("upgrade")
        if (phase != "verify") {
            vault.save(credential())
            if (phase == "seed") return@runBlocking
        }
        try {
            val saved = checkNotNull(vault.load())
            check(saved.expires < Instant.now() && saved.deviceKey != null)
            var calls = 0
            val session = vault.renew(LinkTransport { path, method, auth, body ->
                check(path == "/connection/renew" && method == "POST" && auth == saved.bearer)
                val request = JsonParser.parseString(body!!).asJsonObject
                check(request["deviceKey"].asString == saved.deviceKey)
                calls++
                session(900)
            })
            assertTrue(session.account == account && session.expires > Instant.now())
            assertEquals(1, calls)
            assertTrue(vault.load()!!.bearer != saved.bearer)
        } finally { vault.clear() }
    }

    @Test fun interruptionAfterCommitRecoversFromKeystoreWithoutReusingOldBearer() = runBlocking<Unit> {
        val first = credential()
        vault.save(first)
        var calls = 0
        var head = first.bearer.digest()
        val network = LinkTransport { path,method,auth,body ->
            check(path=="/connection/renew" && method=="POST")
            val obj = JsonParser.parseString(body!!).asJsonObject
            check(obj["deviceKey"].asString==first.deviceKey)
            val next = obj["next"].asString
            check(next==vault.load()!!.pending!!.digest())
            calls++
            if (next==head) throw LinkError(409,issue=SessionIssue.ROTATION_COMMITTED)
            check(auth!!.digest()==head)
            head=next
            if (calls==1) throw java.io.IOException()
            session(900)
        }
        try {
            try { vault.renew(network); fail("expected dropped response") } catch (_: java.io.IOException) { }
            assertTrue(vault.load()!!.pending!=null)
            val reopened = SessionVault(instrumentation.targetContext,host,"device-fixture")
            val newSession = reopened.renew(network)
            assertEquals(3,calls)
            assertEquals(account,newSession.account)
            assertTrue(reopened.load()!!.bearer.digest()==head && reopened.load()!!.pending==null)
        } finally { vault.clear() }
    }

    private var expiry = Instant.EPOCH
    private fun session(seconds: Long): ByteArray {
        expiry = Instant.ofEpochMilli(System.currentTimeMillis() + seconds*1000)
        return """{"session":"${newDeviceSecret()}","accountKey":"$account","username":"fixture","expiresAt":"$expiry","images":false,"faces":false,"remembered":true}""".toByteArray()
    }
    private fun snapshot(): ByteArray {
        val now = Instant.now().minusSeconds(1).toString()
        sample.addProperty("bundleKey",UUID.randomUUID().toString())
        sample.addProperty("collectedAt",now)
        sample.addProperty("expiresAt",expiry.toString())
        sample["observations"].asJsonArray.forEach {
            it.asJsonObject.addProperty("collectedAt",now)
            it.asJsonObject.addProperty("observedAt",now)
        }
        return sample.toString().toByteArray()
    }

    @Test fun expiryRenewsInForegroundAndOfflineUnlinkCannotRestore() = runBlocking<Unit> {
        vault.clear()
        val live = scope()
        val next = scope()
        var logins = 0
        var renewals = 0
        var deletions = 0
        var head = ""
        val network = LinkTransport { path,method,auth,body ->
            when(path) {
                "/auth/start" -> { logins++; """{"entry":"${newDeviceSecret()}"}""".toByteArray() }
                "/auth/finish" -> {
                    val request = JsonParser.parseString(body!!).asJsonObject
                    head=request["head"].asString
                    check(opaque.matches(request["deviceKey"].asString))
                    session(3)
                }
                "/v1/snapshot" -> snapshot()
                "/connection/renew" -> {
                    check(auth!!.digest()==head)
                    renewals++
                    head=JsonParser.parseString(body!!).asJsonObject["next"].asString
                    session(900)
                }
                "/connection/device" -> {
                    check(method=="DELETE" && vault.load()!!.deleting)
                    if (++deletions == 1) throw java.net.UnknownHostException()
                    """{"deleted":true}""".toByteArray()
                }
                else -> error("unexpected request")
            }
        }
        try {
            val repo = InsightRepository(live)
            val ui = InstagramLink(repo,live,network,host,vault)
            withTimeout(5000) { ui.state.first { !it.busy } }
            withContext(Dispatchers.Main) {
                ui.start {}
                ui.complete(Uri.parse("https://$host/app/complete?ticket="+newDeviceSecret()))
            }
            val initial = withTimeout(5000) { repo.session.first { it!=null } }!!
            val fresh = withTimeout(9000) { repo.session.first { it!=null && it.bundleKey!=initial.bundleKey } }!!
            assertEquals(33,fresh.observations.size)
            assertEquals(1,logins)
            assertEquals(1,renewals)
            withContext(Dispatchers.Main) { ui.disconnect() }
            withTimeout(5000) { ui.state.first { it.deleting && it.retry } }
            assertNull(repo.session.value)
            assertTrue(vault.load()!!.deleting)
            live.cancel()
            val relaunched = InstagramLink(InsightRepository(next),next,network,host,vault)
            withTimeout(5000) { relaunched.state.first { !it.active } }
            assertEquals(2,deletions)
            assertNull(vault.load())
            assertEquals(1,renewals)
        } finally { live.cancel(); next.cancel(); vault.clear() }
    }

    @Test fun offlineThenColdServerAndAccountMismatch() = runBlocking<Unit> {
        val first = credential()
        vault.save(first)
        val live=scope()
        val repo=InsightRepository(live)
        var calls=0
        val network=LinkTransport { path,_,_,_ ->
            when(path) {
                "/connection/renew" -> when (++calls) {
                    1 -> throw java.net.UnknownHostException()
                    2 -> session(900)
                    else -> throw LinkError(403,issue=SessionIssue.BINDING_MISMATCH)
                }
                "/v1/snapshot" -> throw LinkError(401,issue=SessionIssue.SESSION_UNAVAILABLE)
                else -> error("unexpected login")
            }
        }
        try {
            val ui=InstagramLink(repo,live,network,host,vault)
            withTimeout(5000) { ui.state.first { it.retry } }
            assertTrue(vault.load()!!.pending!=null)
            withContext(Dispatchers.Main) { ui.retry() }
            withTimeout(5000) { ui.state.first { !it.active && it.status==SessionIssue.BINDING_MISMATCH.notice } }
            assertEquals(3,calls)
            assertNull(repo.session.value)
            assertNull(vault.load())
        } finally { live.cancel(); vault.clear() }
    }
}
