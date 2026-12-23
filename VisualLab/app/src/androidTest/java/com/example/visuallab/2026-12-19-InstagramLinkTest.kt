package com.example.visuallab

import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.visuallab.analysis.FaceResult
import com.example.visuallab.data.*
import com.example.visuallab.data.source.*
import com.example.visuallab.ui.discover.*
import com.example.visuallab.domain.CohortFilter
import com.example.visuallab.domain.DiscoverMode
import com.example.visuallab.domain.PostContext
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
class InstagramLinkTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val host = "studio.example"
    private fun random() = (UUID.randomUUID().toString()+UUID.randomUUID()).replace("-","")

    @Test fun appendRetainsSelectionsAndObservationsAndReplayIsIdempotent() = runBlocking<Unit> {
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val observed = Instant.now().minusSeconds(2)
        val expiry = observed.plusSeconds(60)
        var clock = observed.plusSeconds(2)
        val repo = InsightRepository(scope) { clock }
        val model = DiscoverViewModel(repo) { PhotoRepository(context.contentResolver) }
        val bundle = context.assets.open("2026-12-19-synthetic-worker.json").use { SnapshotReader.read(it) }
            .let { it.copy(collectedAt = observed, expiresAt = expiry, observations =
                it.observations.map { row -> row.copy(observedAt = observed, collectedAt = observed) }) }
        val link = RemoteSession(LinkTransport { _, _, _, _ -> error("Unexpected network request") },
            random(), bundle.accountKey, expiry, "", false, false)
        val first = bundle.parents.first()
        val extra = UUID.randomUUID()
        val batch = UUID.randomUUID()
        val page = bundle.copy(collectedAt = observed.plusSeconds(1),
            parents = listOf(first.copy(parentKey = extra, children = first.children.map {
                it.copy(childKey = UUID.randomUUID(), parentKey = extra)
            })),
            observations = bundle.observations.filter { it.parentKey == first.parentKey }.map {
                it.copy(parentKey = extra, batchKey = batch, observationKey = UUID.randomUUID(),
                    observedAt = observed.plusSeconds(1), collectedAt = observed.plusSeconds(1))
            })
        try {
            withContext(Dispatchers.Main) { repo.connect(bundle, link) }
            withTimeout(5000) { model.state.first { it.snapshot == bundle } }
            val filter = CohortFilter(postedDays = 30)
            withContext(Dispatchers.Main) {
                for (i in first.children.indices) {
                    model.attach(bundle.bundleKey,first.parentKey,i,Uri.parse("content://fixture/$i"))
                }
                model.confirm(bundle.bundleKey,first.parentKey)
                model.confirmContext(bundle.bundleKey,first.parentKey,PostContext(Flag.NO,Flag.UNKNOWN,Flag.NO,null),"시험 연재")
                model.toggleReference(bundle.bundleKey,first.parentKey)
                model.filter(filter)
                model.mode(DiscoverMode.SIMILAR)
                val merged = repo.appendPage(page,link)
                assertEquals(bundle.observations, merged.observations.take(bundle.observations.size))
                assertEquals(page.observations, merged.observations.takeLast(page.observations.size))
                assertSame(merged,repo.appendPage(page,link))
                assertThrows(SnapshotException::class.java) {
                    repo.appendPage(page.copy(accountKey = UUID.randomUUID()),link)
                }
            }
            val merged = withTimeout(5000) { model.state.first { it.snapshot?.parents?.size == 4 } }
            assertTrue(merged.photos.getValue(first.parentKey).confirmed)
            assertEquals(first.parentKey,merged.selectedReference)
            assertEquals(Flag.NO,merged.postContexts[first.parentKey]?.promoted)
            assertEquals(filter,merged.filter)
            assertEquals(DiscoverMode.SIMILAR,merged.mode)
            withContext(Dispatchers.Main) { clock = expiry; repo.expireIfNeeded() }
            withTimeout(5000) { model.state.first { it.expired && it.photos.isEmpty() } }
        } finally { model.viewModelScope.cancel(); scope.cancel() }
    }

    @Test fun identityDiagnosticsAllowOnlyFixedLabels() {
        val attempt = UUID.randomUUID().toString()
        val result = readDiagnostic("""{"diagnostic":{
            "id":"$attempt","stage":"ACCOUNT_CHECK","kind":"INVALID_ID",
            "businessType":"NUMBER","businessCheck":"MATCH","accounts":"ONE",
            "igType":"MISSING","igCheck":"INVALID","session":"NOT_ISSUED",
            "client_business_id":"private-identity","username":"private-identity"
        }}""".toByteArray())!!
        assertEquals(attempt, result.first)
        assertEquals("stage=ACCOUNT_CHECK · kind=INVALID_ID · businessType=NUMBER · businessCheck=MATCH · " +
            "igType=MISSING · igCheck=INVALID · accounts=ONE · session=NOT_ISSUED", result.second)
        val rejected = readDiagnostic("""{"diagnostic":{"id":"$attempt","businessType":"private-identity",
            "businessCheck":123,"igType":"123","accounts":"private-identity"}}""".toByteArray())!!
        assertTrue(rejected.second.isEmpty())
    }

    @Test fun appLinkRejectsSpoofDuplicateAndReplay() {
        val login = LoginAttempt(LinkTransport { _,_,_,_ -> error("unexpected request") },host)
        val ticket = random()
        val url = "https://$host/app/complete?ticket=$ticket"
        for (wrong in listOf(url.replace("https","http"),url.replace(host,"$host.evil"),
            url.replace(host,"$host:443"),url.replace(host,"other@$host"),
            url.replace("/complete","/complete/"),url.replace("ticket=","ticket=%61"),
            url.substringBefore('?'),url.dropLast(1),"$url&ticket=$ticket","$url&extra=x",
            "$url#x","$url#","$url#_=_%20","$url#_%3D_","$url#_=_#","$url#_=_&other=x")) {
            assertTrue(login.ticket(Uri.parse(wrong)) == null)
        }
        assertTrue(ticket == login.ticket(Uri.parse(url)))
        assertNull(login.ticket(Uri.parse(url)))
        assertNull(login.ticket(Uri.parse("$url#_=_")))
        val marked = LoginAttempt(LinkTransport { _,_,_,_ -> error("unexpected request") },host)
        assertTrue(marked.ticket(Uri.parse("$url#_=_")) == ticket)
        assertNull(marked.ticket(Uri.parse(url)))
    }

    @Test fun invalidReturnCanRecoverAndPreviousIntentCannotConsumeNewAttempt() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val repo = InsightRepository(scope)
        var opened = 0
        var exchanges = 0
        val network = LinkTransport { path,_,_,_ ->
            when (path) {
                "/auth/start" -> """{"entry":"${random()}"}""".toByteArray()
                "/auth/finish" -> { exchanges++; throw LinkError(403) }
                else -> error("unexpected request")
            }
        }
        val link = InstagramLink(repo,scope,network,host)
        val previous = "https://$host/app/complete?ticket=" + random()
        val current = "https://$host/app/complete?ticket=" + random()
        try {
            withContext(Dispatchers.Main) {
                link.start { opened++ }
                val waiting = link.state.value
                link.complete(Uri.parse("https://$host/other"))
                link.complete(Uri.parse(previous.replace(host, "$host.evil")))
                assertEquals(waiting, link.state.value)
                link.complete(Uri.parse("$previous#invalid"))
                assertTrue(link.state.value.invalidReturn && !link.state.value.busy)
                assertEquals(0, exchanges)
                link.complete(Uri.parse("$previous#_=_"))
                assertEquals(1, exchanges)
                assertFalse(link.state.value.active)
                link.start { opened++ }
                val second = link.state.value
                link.complete(Uri.parse(previous))
                link.complete(Uri.parse("$previous#_=_"))
                assertEquals(second, link.state.value)
                assertEquals(1, exchanges)
                link.complete(Uri.parse("$current&extra=1"))
                assertTrue(link.state.value.invalidReturn)
                link.start { opened++ }
                assertEquals(3, opened)
                assertFalse(link.state.value.invalidReturn)
                link.complete(Uri.parse(current))
                link.complete(Uri.parse(current))
                assertEquals(2, exchanges)
            }
        } finally { scope.cancel() }
    }

    @Test fun authenticationFailureIsDistinctFromEmptySnapshotAndQueryFailure() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val repo = InsightRepository(scope)
        val diagnosticId = UUID.randomUUID().toString()
        var rejectLogin = true
        var queries = 0
        val network = LinkTransport { path,_,_,_ ->
            when (path) {
                "/auth/start" -> """{"entry":"${random()}","diagnosticId":"$diagnosticId"}""".toByteArray()
                "/auth/finish" -> {
                    if (rejectLogin) throw LinkError(422, "$diagnosticId · code=100 · subcode=36008")
                    val expires = Instant.now().plusSeconds(900)
                    """{"session":"${random()}","accountKey":"${UUID.randomUUID()}","username":"fixture","expiresAt":"$expires","images":false,"faces":false}""".toByteArray()
                }
                "/v1/snapshot" -> throw LinkError(if (++queries == 1) 422 else 502)
                else -> error("unexpected request")
            }
        }
        val link = InstagramLink(repo,scope,network,host)
        fun connect() {
            link.start { }
            link.complete(Uri.parse("https://$host/app/complete?ticket=" + random()))
        }
        try {
            withContext(Dispatchers.Main) {
                connect()
                assertTrue(link.state.value.status.contains("인증에 실패"))
                assertFalse(link.state.value.active)
                assertTrue(link.diagnostic.value.orEmpty().contains("subcode=36008"))
                assertEquals(0, queries)
                rejectLogin = false
                connect()
            }
            val empty = withTimeout(5000) { link.state.first { it.retry } }
            assertTrue(empty.active)
            assertEquals("가져올 사진 캐러셀이 없습니다.",empty.status)
            withContext(Dispatchers.Main) { link.retry() }
            val failed = withTimeout(5000) { link.state.first { it.retry && it.status != empty.status } }
            assertTrue(failed.status.contains("게시물 조회에 실패"))
            assertNull(repo.session.value)
        } finally { scope.cancel() }
    }

    @Test fun workerContractToDiscoverAndSelectedReferenceWithRetryAndDisconnect() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val repo = InsightRepository(scope)
        val model = DiscoverViewModel(repo) { PhotoRepository(context.contentResolver) }
        val raw = context.assets.open("2026-12-19-synthetic-worker.json").bufferedReader().use { it.readText() }
        val root = JsonParser.parseString(raw).asJsonObject
        val now = Instant.now().minusSeconds(2)
        val expires = now.plusSeconds(900)
        root.addProperty("collectedAt",now.toString())
        root.addProperty("expiresAt",expires.toString())
        root["observations"].asJsonArray.forEach { row ->
            row.asJsonObject.addProperty("observedAt",now.toString())
            row.asJsonObject.addProperty("collectedAt",now.toString())
        }
        val account = root["accountKey"].asString
        val session = random()
        val entry = random()
        var removed = false
        var photos = 0
        val network = LinkTransport { path,method,auth,_ ->
            if (path.startsWith("/v1/") || method=="DELETE") check(auth == session)
            when (path) {
                "/auth/start" -> """{"entry":"$entry"}""".toByteArray()
                "/auth/finish" -> """{"accountKey":"$account","session":"$session","username":"fixture","expiresAt":"$expires","images":true,"faces":false}""".toByteArray()
                "/v1/snapshot" -> root.toString().toByteArray()
                "/connection" -> { check(method=="DELETE"); removed=true; byteArrayOf() }
                else -> {
                    check(path.startsWith("/v1/image/"))
                    when (++photos) {
                        1 -> throw LinkError(502)
                        2 -> return@LinkTransport byteArrayOf(0, 1, 2)
                        3 -> throw LinkError(404)
                    }
                    val name = if (photos%2==0) "06_carousel_01.png" else "07_carousel_02.png"
                    context.assets.open(name).use { it.readBytes() }
                }
            }
        }
        val link = InstagramLink(repo,scope,network,host)
        try {
            withContext(Dispatchers.Main) {
                link.start { check(it.host==host && it.path=="/auth/browser") }
                val callback = "https://$host/app/complete?ticket=" + random()
                link.complete(Uri.parse("$callback#_=_"))
                link.complete(Uri.parse(callback))
            }
            val initial = withTimeout(30000) { model.state.first { it.processed.size==13 && it.failedImages.size==3 } }
            val bundle = initial.snapshot!!
            assertEquals(33,bundle.observations.count { it.value==0L && it.state==ObservationState.VALUE })
            assertEquals(11, link.metricCounts.value.size)
            assertTrue(link.metricCounts.value.values.all { it.values == 3 && it.missing == 0 && it.errors == 0 })
            val parent = bundle.parents.first().parentKey
            val initialSlots = initial.photos.getValue(parent).slots
            for ((slot, reason) in listOf(ReferenceFailure.DOWNLOAD, ReferenceFailure.DECODE, ReferenceFailure.ACCESS).withIndex()) {
                assertEquals(ReferencePhoto.Failed(reason), model.analyze(bundle.bundleKey, initialSlots.getValue(slot)))
            }
            assertEquals(16, photos)
            withContext(Dispatchers.Main) {
                model.confirm(bundle.bundleKey,parent)
                assertFalse(model.state.value.photos.getValue(parent).confirmed)
                model.retryFailed()
            }
            withTimeout(10000) { model.state.first { it.processed.size==16 && it.failedImages.isEmpty() } }
            withContext(Dispatchers.Main) {
                model.confirm(bundle.bundleKey,parent)
                model.toggleReference(bundle.bundleKey,parent)
            }
            val selected = model.state.value
            assertEquals(parent,selected.selectedReference)
            val mapping = selected.photos.getValue(parent)
            assertTrue(mapping.confirmed)
            val uri = mapping.slots.getValue(0)
            assertEquals(bundle.parents.first().children.first().childKey.toString(),uri.lastPathSegment)
            val cover = model.analyze(bundle.bundleKey,uri) as ReferencePhoto.Ready
            assertSame(FaceResult.Withheld,cover.analysis.faces)
            assertTrue(cover.analysis.pixels.luminance in 0.1..0.3)
            assertNotNull(model.albumSummary(bundle.bundleKey,mapping))
            assertEquals(19,photos)
            withContext(Dispatchers.Main) { link.disconnect() }
            withTimeout(3000) { model.state.first { it.snapshot==null && it.references.isEmpty() } }
            assertTrue(removed)
            assertNull(repo.remote)
            assertTrue(model.analyze(bundle.bundleKey,uri) is ReferencePhoto.Failed)
        } finally { model.viewModelScope.cancel(); scope.cancel() }
    }

    @Test fun mismatchIsRejectedAndFaceGateIsIndependent() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val repo = InsightRepository(scope)
            val bytes = context.assets.open("09_closeup.png").use { it.readBytes() }
            val photos = PhotoRepository(context.contentResolver)
            assertSame(FaceResult.Withheld,photos.analyzeWithPolicy(false) { bytes.inputStream() }.faces)
            assertTrue(photos.analyzeWithPolicy(true) { bytes.inputStream() }.faces is FaceResult.Detected)
            val raw = context.assets.open("2026-12-19-synthetic-worker.json").use { SnapshotReader.read(it) }
            val remote = RemoteSession(LinkTransport { _,_,_,_ -> error("unexpected") },random(),UUID.randomUUID(),
                raw.expiresAt,"",true,false)
            assertEquals(SnapshotIssue.SESSION_ACCOUNT,
                assertThrows(SnapshotException::class.java) { repo.connect(raw,remote) }.issue)
            val differentExpiry = RemoteSession(LinkTransport { _,_,_,_ -> error("unexpected") },
                random(), raw.accountKey, raw.expiresAt.plusMillis(1), "", true, false)
            assertEquals(SnapshotIssue.SESSION_EXPIRY,
                assertThrows(SnapshotException::class.java) { repo.connect(raw,differentExpiry) }.issue)
            assertNull(repo.session.value)
            assertNull(repo.remote)
        } finally { scope.cancel() }
    }

    @Test fun delayedImageCannotReturnAfterDisconnectOrExpiry() = runBlocking {
        for (expire in listOf(false, true)) {
            val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
            val observed = Instant.now().minusSeconds(1)
            val expires = observed.plusSeconds(60)
            var clock = observed
            val repo = InsightRepository(scope) { clock }
            val model = DiscoverViewModel(repo) { PhotoRepository(context.contentResolver) }
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            var requests = 0
            val bundle = context.assets.open("2026-12-19-synthetic-worker.json").use { SnapshotReader.read(it) }
                .let { snapshot ->
                    snapshot.copy(collectedAt = observed, expiresAt = expires, observations =
                        snapshot.observations.map { it.copy(observedAt = observed, collectedAt = observed) })
                }
            val bytes = context.assets.open("06_carousel_01.png").use { it.readBytes() }
            val remote = RemoteSession(LinkTransport { path, _, _, _ ->
                check(path.startsWith("/v1/image/"))
                requests++
                started.complete(Unit)
                try {
                    release.await()
                } catch (_: CancellationException) {
                    cancelled.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
                bytes
            }, random(), bundle.accountKey, expires, "", true, false)
            try {
                withContext(Dispatchers.Main) { repo.connect(bundle, remote) }
                withTimeout(5000) { started.await() }
                val uri = model.state.value.photos.getValue(bundle.parents.first().parentKey).slots.getValue(0)
                val reader = async { model.analyze(bundle.bundleKey, uri) }
                try {
                    withContext(Dispatchers.Main) {
                        if (expire) {
                            clock = expires
                            repo.expireIfNeeded()
                        } else repo.discard()
                    }
                    withTimeout(5000) { cancelled.await() }
                } finally { release.complete(Unit) }
                assertEquals(ReferencePhoto.Failed(ReferenceFailure.ACCESS), withTimeout(5000) { reader.await() })
                val ended = withTimeout(5000) { model.state.first { it.snapshot == null } }
                assertEquals(expire, ended.expired)
                assertTrue(ended.photos.isEmpty() && ended.processed.isEmpty() && ended.failedImages.isEmpty())
                assertEquals(1, requests)
            } finally {
                release.complete(Unit)
                model.viewModelScope.cancel()
                scope.cancel()
            }
        }
    }
}
