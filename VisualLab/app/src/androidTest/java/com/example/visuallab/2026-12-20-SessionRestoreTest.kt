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
import java.io.File
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SessionRestoreTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val host = "studio.example"
    private val vault = SessionVault(context, host, "fixture")
    private val file = File(context.noBackupFilesDir,"visual-lab.fixture.v1")
    private fun random() = (UUID.randomUUID().toString()+UUID.randomUUID()).replace("-","")
    private fun proof(seconds: Long = 500) = SessionProof(random(),UUID.randomUUID(),
        Instant.ofEpochMilli(System.currentTimeMillis()+seconds*1000))
    private fun scope() = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

    @Test fun vaultIsBoundToHostAndRejectsTampering() {
        val value = proof()
        try {
            vault.save(value)
            val data = file.readBytes()
            assertEquals(116,data.size)
            assertFalse(data.decodeToString().contains(value.bearer))
            assertTrue(vault.load()?.bearer == value.bearer)
            assertThrows(Exception::class.java) { SessionVault(context,"different.invalid","fixture").load() }
            vault.save(value)
            assertFalse(file.readBytes().contentEquals(data))
            data[33] = data[33].inc()
            file.writeBytes(data)
            assertThrows(Exception::class.java) { vault.load() }
            assertFalse(value.toString().contains(value.bearer))
        } finally { vault.clear() }
    }

    @Test fun sameSignatureUpdate() {
        val slot = SessionVault(context,host,"upgrade-test")
        when (InstrumentationRegistry.getArguments().getString("upgrade")) {
            "seed" -> slot.save(proof())
            "verify" -> try { assertTrue(checkNotNull(slot.load()).expires > Instant.now()) }
                finally { slot.clear() }
            else -> { slot.save(proof()); try { assertNotNull(slot.load()) } finally { slot.clear() } }
        }
    }

    @Test fun coldStartOfflineRetryRestoreAndDisconnect() = runBlocking<Unit> {
        vault.clear()
        val raw = instrumentation.context.assets.open("2026-12-19-synthetic-worker.json")
            .bufferedReader().use { JsonParser.parseString(it.readText()).asJsonObject }
        val now = Instant.ofEpochMilli(System.currentTimeMillis()-1000)
        val expires = now.plusSeconds(900)
        raw.addProperty("collectedAt",now.toString())
        raw.addProperty("expiresAt",expires.toString())
        raw["observations"].asJsonArray.forEach {
            it.asJsonObject.addProperty("collectedAt",now.toString())
            it.asJsonObject.addProperty("observedAt",now.toString())
        }
        val account = raw["accountKey"].asString
        val session = random()
        var starts = 0
        var resumes = 0
        var snapshots = 0
        var removed = false
        val network = LinkTransport { path,method,auth,body ->
            when (path) {
                "/auth/start" -> { starts++; """{"entry":"${random()}"}""".toByteArray() }
                "/auth/finish" -> """{"session":"$session","accountKey":"$account","expiresAt":"$expires","username":"fixture","images":false,"faces":false}""".toByteArray()
                "/connection/resume" -> {
                    check(method == "POST" && auth == session && body!!.contains(account))
                    if (++resumes == 1) throw java.net.UnknownHostException("fixture")
                    """{"accountKey":"$account","deadline":${expires.toEpochMilli()},"username":"fixture","images":false,"faces":false}""".toByteArray()
                }
                "/v1/snapshot" -> { check(auth == session); snapshots++; raw.toString().toByteArray() }
                "/connection" -> { check(method=="DELETE" && auth==session && !file.exists()); removed=true; byteArrayOf() }
                else -> error("unexpected path")
            }
        }
        val first = scope()
        val next = scope()
        try {
            val r1 = InsightRepository(first)
            val a = InstagramLink(r1,first,network,host,vault)
            withTimeout(5000) { a.state.first { !it.busy } }
            withContext(Dispatchers.Main) {
                a.start {}
                a.complete(Uri.parse("https://$host/app/complete?ticket=" + random()))
            }
            withTimeout(5000) { r1.session.first { it != null } }
            first.cancel()
            assertTrue(vault.load()?.bearer == session)
            val r2 = InsightRepository(next)
            val b = InstagramLink(r2,next,network,host,vault)
            val offline = withTimeout(5000) { b.state.first { it.retry } }
            assertTrue(offline.restoring && offline.account == null && offline.status.contains("네트워크"))
            assertTrue(file.exists() && r2.session.value==null && r2.remote==null)
            assertEquals("RESTORE=ANDROID_DNS",b.diagnostic.value)
            withContext(Dispatchers.Main) { b.retry() }
            val restored = withTimeout(5000) { r2.session.first { it != null } }!!
            assertEquals(expires,restored.expiresAt)
            assertEquals(33,restored.observations.size)
            assertEquals(1,starts)
            assertEquals(2,resumes)
            assertEquals(2,snapshots)
            withContext(Dispatchers.Main) { b.disconnect() }
            withTimeout(5000) { b.state.first { !it.active } }
            assertTrue(removed && !file.exists() && r2.session.value==null && b.metricCounts.value.isEmpty())
        } finally { first.cancel(); next.cancel(); vault.clear() }
    }

    @Test fun expiredLostMismatchedAndDeniedNeverPublish() = runBlocking<Unit> {
        for (reason in listOf(SessionIssue.SESSION_EXPIRED,SessionIssue.SESSION_UNAVAILABLE,
            SessionIssue.REQUEST_INVALID,SessionIssue.BINDING_MISMATCH,SessionIssue.META_AUTH)) {
            val live = scope()
            try {
                val saved = proof(if (reason==SessionIssue.SESSION_EXPIRED) -1 else 300)
                vault.save(saved)
                var requests = 0
                val repo = InsightRepository(live)
                val worker = LinkTransport { path,_,_,_ ->
                    requests++
                    check(path=="/connection/resume")
                    if (reason==SessionIssue.BINDING_MISMATCH)
                        """{"accountKey":"different","deadline":${saved.expires.toEpochMilli()}}""".toByteArray()
                    else throw LinkError(reason.status,issue=reason)
                }
                val ui = InstagramLink(repo,live,worker,host,vault)
                withTimeout(5000) { ui.diagnostic.first { it=="RESTORE=${reason.name}" } }
                assertEquals(if (reason==SessionIssue.SESSION_EXPIRED) 0 else 1,requests)
                assertTrue(!file.exists() && !ui.state.value.active && repo.session.value==null)
                assertEquals(reason.notice,ui.state.value.status)
            } finally { live.cancel(); vault.clear() }
        }
        assertNull(SessionIssue.parse(401,"unknown-private-data"))
        assertNull(SessionIssue.parse(409,"SESSION_EXPIRED"))
    }

    @Test fun offlineDisconnectCancelsPendingRestoreAndErasesBeforeNetwork() = runBlocking<Unit> {
        val live = scope()
        val gate = CompletableDeferred<Unit>()
        try {
            vault.save(proof())
            val repo = InsightRepository(live)
            val worker = LinkTransport { path,_,_,_ ->
                if (path=="/connection/resume") { gate.complete(Unit); awaitCancellation() }
                check(path=="/connection" && !file.exists())
                throw java.io.IOException()
            }
            val ui = InstagramLink(repo,live,worker,host,vault)
            withTimeout(5000) { gate.await() }
            withContext(Dispatchers.Main) { ui.disconnect() }
            withTimeout(5000) { ui.state.first { !it.active } }
            assertTrue(ui.state.value.status.contains("서버 삭제 미확인"))
            assertTrue(!file.exists() && repo.session.value==null)
        } finally { live.cancel(); vault.clear() }
    }
}
