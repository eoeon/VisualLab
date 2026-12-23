package com.example.visuallab.ui.source

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.visuallab.BuildConfig
import com.example.visuallab.data.*
import com.example.visuallab.data.source.Metric
import com.example.visuallab.data.source.MediaType
import com.example.visuallab.data.source.ObservationState
import com.example.visuallab.data.source.SnapshotException
import com.example.visuallab.data.source.SnapshotIssue
import com.example.visuallab.data.source.SnapshotV1
import com.example.visuallab.ui.common.Caption
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant

internal data class LinkState(val status: String = "", val active: Boolean = false,
    val account: String? = null, val busy: Boolean = false, val retry: Boolean = false,
    val loginSecondsRemaining: Int? = null, val loginExpired: Boolean = false,
    val invalidReturn: Boolean = false, val hasMore: Boolean = false,
    val restoring: Boolean = false, val checkingStorage: Boolean = false, val deleting: Boolean = false)

internal data class MetricCounts(val values: Int = 0, val missing: Int = 0, val errors: Int = 0)

private const val LOGIN_WINDOW_MS = 300_000L

internal class InstagramLink(
    private val repo: InsightRepository, private val scope: CoroutineScope,
    private val network: LinkTransport = WorkerTransport(), private val host: String = BuildConfig.LINK_HOST,
    private val vault: SessionVault? = null
) {
    val configured = !host.endsWith(".invalid")
    private var attempt: LoginAttempt? = null
    private var loginDeadline = 0L
    // Remember only fingerprints across attempts in this ViewModel, never the return URLs.
    private val handledReturns = linkedSetOf<List<Byte>>()
    private var link: RemoteSession? = repo.remote
    private var published = link != null
    private var nextCursor: String? = link?.cursor
    private var pageNumber = link?.pages ?: 0
    private var pending: SessionProof? = null
    private var storageNotice = ""
    private var foreground = true
    private var recovering = false
    private var task: Job? = null
    private var timer: Job? = null
    private val mutable = MutableStateFlow(LinkState())
    val state = mutable.asStateFlow()
    private val mutableDiagnostic = MutableStateFlow<String?>(null)
    val diagnostic = mutableDiagnostic.asStateFlow()
    private val mutableMetricCounts = MutableStateFlow<Map<Metric, MetricCounts>>(emptyMap())
    val metricCounts = mutableMetricCounts.asStateFlow()
    private var diagnosticTimer: Job? = null
    private var sessionDiagnostic: String? = null

    private fun showDiagnostic(value: String?) {
        diagnosticTimer?.cancel()
        mutableDiagnostic.value = value
        if (value != null) diagnosticTimer = scope.launch {
            delay(LOGIN_WINDOW_MS)
            mutableDiagnostic.value = null
            sessionDiagnostic = null
        }
    }

    private fun failureCode(error: Exception) = when (error) {
        is SnapshotException -> error.issue.name
        is LinkError -> error.issue?.name ?: "HTTP_${error.status.coerceIn(100, 599)}"
        is java.net.SocketTimeoutException -> "ANDROID_TIMEOUT"
        is javax.net.ssl.SSLException -> "ANDROID_TLS"
        is java.net.UnknownHostException -> "ANDROID_DNS"
        is java.io.IOException -> "ANDROID_IO"
        else -> "ANDROID_RESPONSE"
    }

    init {
        link?.let { connected(it) }
        if (configured && link == null && repo.session.value == null && vault != null) {
            mutable.value = LinkState("기기 연결 정보 확인 중", active=true, busy=true, checkingStorage=true)
            runTask {
                val proof = try { withContext(Dispatchers.IO) { vault.load() } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    clear("저장된 연결 정보를 확인할 수 없습니다. 다시 연결하세요.")
                    return@runTask
                }
                if (proof == null) {
                    mutable.value = LinkState()
                    return@runTask
                }
                pending = proof
                if (proof.deviceKey == null) timer = scope.launch {
                    delay(Duration.between(Instant.now(), proof.expires).toMillis().coerceAtLeast(1))
                    if (pending === proof) clear(SessionIssue.SESSION_EXPIRED.notice)
                }
                restore(proof)
            }
        }
        scope.launch {
            repo.session.collect { data ->
                if (data == null && published && repo.remote == null) {
                    if (repo.expired && link?.device != null) restartSession()
                    else clear("세션이 종료되었습니다. 다시 연결하세요.")
                }
            }
        }
    }

    private suspend fun restore(proof: SessionProof) {
        mutable.value = LinkState("서버에서 연결 확인 중", active=true, busy=true, restoring=true)
        if (proof.deleting) {
            finishDelete(proof)
            return
        }
        val restored = if (proof.deviceKey != null) checkNotNull(vault).renew(network)
            else proof.resume(network)
        currentCoroutineContext().ensureActive()
        if (pending !== proof || repo.session.value != null) return
        pending = null
        sessionDiagnostic = if (proof.deviceKey == null) "RESTORE=OK" else "RESTORE=OK · NEW_SESSION=1"
        connected(restored)
        collect(restored)
    }

    fun foreground(active: Boolean) {
        foreground = active
        if (active) {
            expireIfNeeded()
            pending?.takeIf { it.deviceKey != null && state.value.retry && !it.deleting }?.let { retry() }
        }
    }

    private fun restartSession() {
        val current = link ?: return
        val proof = current.device ?: return
        published = false
        pending = proof
        link = null
        nextCursor = null
        pageNumber = 0
        timer?.cancel()
        showDiagnostic(null)
        sessionDiagnostic = null
        mutableMetricCounts.value = emptyMap()
        repo.revokeIfCurrent(current)
        mutable.value = LinkState("연결 갱신 대기 중", active=true, retry=true, restoring=true)
        if (foreground) runTask { restore(proof) }
    }

    fun expireIfNeeded() {
        if (pending?.deviceKey != null) return
        val deadline = pending?.expires ?: link?.expires ?: return
        if (deadline <= Instant.now() && link?.device != null) {
            restartSession()
            return
        }
        if (deadline <= Instant.now()) {
            clear(SessionIssue.SESSION_EXPIRED.notice)
            showDiagnostic("SESSION_EXPIRED")
        }
    }

    private fun eraseCredential(): String = try {
        vault?.clear()
        ""
    } catch (_: Exception) { " · 기기 삭제 오류, 설정에서 앱 데이터를 지우세요." }

    private fun clear(message: String, loginExpired: Boolean = false) {
        task?.cancel()
        timer?.cancel()
        attempt = null
        val previous = link
        pending = null
        recovering = false
        storageNotice = eraseCredential()
        sessionDiagnostic = null
        if (previous != null || state.value.restoring) showDiagnostic(null)
        published = false
        link = null
        nextCursor = null
        pageNumber = 0
        if (previous != null) repo.revokeIfCurrent(previous)
        mutableMetricCounts.value = emptyMap()
        mutable.value = LinkState(message + storageNotice, loginExpired = loginExpired)
    }

    private fun expireLogin() = clear("로그인 시간이 만료되었습니다.", loginExpired = true)

    private fun connected(value: RemoteSession) {
        link = value
        mutable.value = LinkState("연결 완료",true,value.username,hasMore=nextCursor != null)
        timer?.cancel()
        timer = scope.launch {
            delay(Duration.between(Instant.now(),value.expires).toMillis().coerceAtLeast(0))
            if (link === value) {
                if (value.device != null) restartSession()
                else clear("세션 만료 · 다시 연결하세요.")
            }
        }
    }

    private fun runTask(action: suspend () -> Unit) {
        task?.cancel()
        task = scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                ensureActive()
                val status = (e as? LinkError)?.status
                val issue = (e as? LinkError)?.issue
                if (link?.device != null && issue in setOf(SessionIssue.SESSION_UNAVAILABLE, SessionIssue.SESSION_EXPIRED)) {
                    val automatic = !recovering
                    recovering = true
                    if (automatic) restartSession()
                    else mutable.value = LinkState("연결을 다시 확인하세요.", true, retry=true)
                    return@launch
                }
                val isSession = link != null || pending != null
                val fatalSnapshot = (e as? SnapshotException)?.issue in setOf(
                    SnapshotIssue.SESSION_ACCOUNT, SnapshotIssue.SESSION_EXPIRY, SnapshotIssue.EXPIRED)
                val message = issue?.notice ?: when (status) {
                    401 -> if (isSession) "서버에서 세션을 확인하지 못했습니다. 다시 연결하세요."
                        else "로그인 요청을 확인하지 못했습니다. 다시 연결하세요."
                    403 -> "승인 취소 또는 등록 계정·권한 불일치"
                    422 -> if (link == null) "Instagram 인증에 실패했습니다. 다시 연결하세요."
                        else "가져올 사진 캐러셀이 없습니다."
                    502 -> if (pending != null) "서버 연결을 확인하지 못했습니다. 다시 시도하세요."
                        else if (link == null) "Instagram 인증 응답을 확인할 수 없습니다. 다시 연결하세요."
                        else "게시물 조회에 실패했습니다. 잠시 후 다시 시도하세요."
                    429 -> "요청 한도 도달 · 잠시 후 다시 시도하세요."
                    503 -> "인증 구성 확인이 필요합니다."
                    else -> when {
                        fatalSnapshot -> "세션 정보가 일치하지 않거나 만료되었습니다. 다시 연결하세요."
                        e is java.io.IOException && status == null -> "네트워크 연결을 확인한 후 다시 시도하세요."
                        else -> "연결 실패 · 브라우저와 네트워크를 확인하세요."
                    }
                }
                val phase = if (pending != null) "RESTORE" else "SNAPSHOT"
                if (!isSession || status == 401 || status == 403 || fatalSnapshot) clear(message)
                else mutable.value = LinkState(message + storageNotice,true,link?.username,
                    retry=true,hasMore=nextCursor != null,restoring=pending != null)
                if (isSession) showDiagnostic("$phase=${failureCode(e)}")
            }
        }
    }

    fun start(open: (Uri) -> Unit) {
        if (state.value.invalidReturn) clear("")
        if (!configured || repo.session.value != null || state.value.active) return
        sessionDiagnostic = null
        showDiagnostic(null)
        val login = LoginAttempt(network,host)
        attempt = login
        loginDeadline = SystemClock.elapsedRealtime() + LOGIN_WINDOW_MS
        mutable.value = LinkState("공식 브라우저에서 5분 이내에 승인하세요.",
            active = true, busy = true, loginSecondsRemaining = (LOGIN_WINDOW_MS / 1000).toInt())
        timer = scope.launch {
            while (attempt === login) {
                val remaining = loginDeadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) {
                    expireLogin()
                    break
                }
                mutable.update { it.copy(loginSecondsRemaining = ((remaining + 999) / 1000).toInt()) }
                delay((remaining - 1) % 1000 + 1)
            }
        }
        runTask { val uri = login.entry(); if (attempt === login) {
            showDiagnostic(login.attemptId?.let { "$it · START=OK" })
            open(uri)
        } }
    }

    fun complete(uri: Uri) {
        val login = attempt ?: return
        if (!login.isReturnAddress(uri)) return
        if (SystemClock.elapsedRealtime() >= loginDeadline) {
            expireLogin()
            return
        }
        val fingerprint = uri.encodedQuery?.takeIf { it.length == "ticket=".length + 64 }?.let {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toList()
        }
        if (fingerprint != null && fingerprint in handledReturns) return
        val ticket = login.ticket(uri)
        if (ticket == null || fingerprint == null) {
            showDiagnostic(login.attemptId?.let { "$it · RETURN=REJECTED" })
            // Keep the active attempt available for a valid return until the user retries.
            mutable.update { it.copy(
                status = "복귀 주소를 확인할 수 없습니다. 브라우저에서 승인을 마치거나 다시 시도하세요.",
                busy = false, invalidReturn = true
            ) }
            return
        }
        handledReturns.add(fingerprint)
        if (handledReturns.size > 32) handledReturns.remove(handledReturns.first())
        attempt = null
        timer?.cancel()
        mutable.value = LinkState("계정 확인 중",true,busy=true)
        runTask {
            val result = try { login.finish(ticket, remember = vault != null) }
            catch (error: Exception) {
                if (error is CancellationException) throw error
                showDiagnostic((login.diagnostic ?: login.attemptId)?.let {
                    "$it · RETURN=OK · SESSION_FINISH=${failureCode(error)}"
                })
                throw error
            }
            currentCoroutineContext().ensureActive()
            sessionDiagnostic = login.diagnostic ?: login.attemptId
            showDiagnostic(sessionDiagnostic?.let { "$it · RETURN=OK · SESSION_FINISH=OK" })
            connected(result)
            storageNotice = ""
            if (vault != null) try {
                vault.commit(result.proof())
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (result.device != null) {
                    disconnect()
                    return@runTask
                }
                storageNotice = " · 재실행 복원 정보 저장 실패" + eraseCredential()
            }
            collect(result)
        }
    }

    private suspend fun collect(current: RemoteSession) {
        val cursor = nextCursor
        mutable.value = LinkState(if (cursor == null) "게시물과 성과 가져오는 중" else "다음 게시물 가져오는 중",
            true,current.username,true,hasMore=cursor != null)
        val page = try {
            val received = current.snapshot(repo,cursor)
            currentCoroutineContext().ensureActive()
            if (link !== current) return
            received.snapshot?.let {
                if (repo.session.value == null) repo.connect(it,current) else repo.appendPage(it,current)
            }
            received
        }
        catch (error: Exception) {
            if (error is CancellationException) throw error
            showDiagnostic(sessionDiagnostic?.let { "$it · SNAPSHOT=${failureCode(error)}" })
            throw error
        }
        recovering = false
        nextCursor = page.next
        pageNumber++
        current.cursor = nextCursor
        current.pages = pageNumber
        val snapshot = repo.session.value
        if (snapshot != null) {
            published = true
            publishCounts(snapshot, page)
        }
        val partial = snapshot?.observations?.any { it.state == ObservationState.ERROR } == true
        val status = when {
            partial && nextCursor == null -> "수집 완료 · 일부 지표 조회 실패"
            partial -> "일부 지표 조회 실패 · 수집된 게시물은 계속 볼 수 있습니다."
            snapshot == null && nextCursor == null -> "가져올 사진 캐러셀이 없습니다."
            nextCursor == null -> "게시물 수집 완료"
            else -> "연결 완료"
        }
        mutable.value = LinkState(status + storageNotice,true,current.username,hasMore=nextCursor != null)
    }

    private fun publishCounts(snapshot: SnapshotV1, page: RemoteSession.Page) {
        val byMetric = snapshot.observations.groupBy { it.metric }
        mutableMetricCounts.value = Metric.entries.associateWith { metric ->
            val rows = byMetric[metric].orEmpty()
            MetricCounts(rows.count { it.state == ObservationState.VALUE },
                rows.count { it.state != ObservationState.VALUE && it.state != ObservationState.ERROR } +
                    (snapshot.parents.size - rows.map { it.parentKey }.distinct().size),
                rows.count { it.state == ObservationState.ERROR })
        }
        showDiagnostic(run {
            val counts = mutableMetricCounts.value.values
            val images = snapshot.parents.sumOf { parent -> parent.children.count { it.mediaType == MediaType.IMAGE } }
            val parents = snapshot.parents.associateBy { it.parentKey }
            val reachInWeekWindow = snapshot.observations.filter { row ->
                val posted = parents.getValue(row.parentKey).postedAt
                row.metric == Metric.reach && row.state == ObservationState.VALUE &&
                    row.observedAt >= posted.plusSeconds(162 * 3600L) &&
                    row.observedAt <= posted.plusSeconds(174 * 3600L)
            }.distinctBy { row -> row.parentKey }.size
            sessionDiagnostic?.let { "$it · " }.orEmpty() + "SNAPSHOT=OK · POSTS=${snapshot.parents.size} · IMAGE_REFS=$images · " +
                "METRICS=${counts.count { it.values > 0 }} · VALUES=${counts.sumOf { it.values }} · " +
                "MISSING=${counts.sumOf { it.missing }} · ERRORS=${counts.sumOf { it.errors }} · " +
                "REACH_162_174H=$reachInWeekWindow · PAGE=$pageNumber · ADDED=${page.snapshot?.parents?.size ?: 0}" +
                page.timing?.let { timing -> " · $timing" }.orEmpty()
        })
    }

    fun retry() {
        if (state.value.busy || !state.value.retry) return
        if (recovering && link?.device != null) { restartSession(); return }
        pending?.let { proof -> runTask { restore(proof) }; return }
        link?.let { runTask { collect(it) } }
    }
    fun loadMore() {
        if (state.value.busy || state.value.retry || nextCursor == null) return
        link?.let { runTask { collect(it) } }
    }

    private suspend fun finishDelete(receipt: SessionProof) {
        mutable.value = LinkState("연결 해제 중",true,busy=true)
        try {
            receipt.disconnect(network)
            currentCoroutineContext().ensureActive()
            clear("연결 해제 완료 · Meta 권한 철회는 계정 설정에서 진행하세요.")
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            mutable.value = LinkState("기기 연결 해제 · 서버 삭제 대기 중" + storageNotice,
                active=true, retry=true, restoring=true, deleting=true)
        }
    }

    fun disconnect() {
        val old = link?.proof() ?: pending
        if (old?.deviceKey != null) {
            task?.cancel()
            val receipt = SessionProof(newDeviceSecret(), old.account, Instant.EPOCH, old.deviceKey, deleting=true)
            // Replace the rotating proof with a delete-only receipt before any network call.
            storageNotice = try { checkNotNull(vault).save(receipt); "" }
                catch (_: Exception) { " · 삭제 대기 정보 저장 실패" + eraseCredential() }
            published = false
            pending = receipt
            val current = link
            link = null
            timer?.cancel()
            showDiagnostic(null)
            sessionDiagnostic = null
            mutableMetricCounts.value = emptyMap()
            nextCursor = null
            pageNumber = 0
            recovering = false
            if (current != null) repo.revokeIfCurrent(current)
            runTask { finishDelete(receipt) }
            return
        }
        clear(if (old == null) "로그인을 취소했습니다." else "연결 해제 중")
        if (old != null) {
            mutable.value = LinkState("연결 해제 중",true,busy=true)
            task = scope.launch {
                mutable.value = try {
                    old.disconnect(network)
                    LinkState("연결 해제 완료 · Meta 권한 철회는 계정 설정에서 진행하세요." + storageNotice)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { LinkState("서버 삭제 미확인 · 세션은 발급 후 15분에 만료됩니다." + storageNotice) }
            }
        }
    }
}

@Composable
internal fun InstagramPanel(link: InstagramLink, available: Boolean) {
    val context = LocalContext.current
    val state by link.state.collectAsStateWithLifecycle()
    val diagnostic by link.diagnostic.collectAsStateWithLifecycle()
    val metricCounts by link.metricCounts.collectAsStateWithLifecycle()
    var showMetricCounts by remember { mutableStateOf(false) }
    if (!state.active || state.invalidReturn) {
        Button(enabled = link.configured && available, onClick = {
            link.start { uri -> context.startActivity(Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
        }) { Text(if (state.loginExpired || state.invalidReturn) "Instagram 연결 다시 시도" else "Instagram 연결하기") }
        if (!link.configured) Caption("인증 서버 설정 전 · 스냅샷으로 이용할 수 있습니다.")
    }
    var expanded by remember(state.account, state.active) { mutableStateOf(false) }
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (state.account != null || diagnostic != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (state.account != null) Text("Instagram  ·  연결됨", style = MaterialTheme.typography.titleMedium)
                if (state.status.isNotBlank() && state.status != "연결 완료") Caption(state.status)
            }
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "닫기" else "연결 정보") }
        }
    } else if (state.status.isNotBlank()) Caption(state.status)
    if (expanded) {
        state.account?.takeIf { it.isNotBlank() }?.let { Text("@$it") }
        if (diagnostic != null) {
            var details by remember { mutableStateOf(false) }
            TextButton(onClick = { details = !details }) { Text(if (details) "진단 접기" else "기술 진단") }
            if (details) diagnostic?.let { Caption(it) }
        }
        if (metricCounts.isNotEmpty()) {
            TextButton(onClick = { showMetricCounts = !showMetricCounts }) {
                Text(if (showMetricCounts) "지표별 수집 결과 접기" else "지표별 수집 결과")
            }
            if (showMetricCounts) metricCounts.forEach { (metric, counts) ->
                Caption("${metric.name} · 성공 ${counts.values} · 결측·미지원 ${counts.missing} · 실패 ${counts.errors}")
            }
        }
    }
    state.loginSecondsRemaining?.let { seconds ->
        Caption("남은 시간 %d:%02d".format(seconds / 60, seconds % 60))
    }
    if (state.retry && !state.hasMore) TextButton(onClick = link::retry) { Text(if (state.deleting) "서버 삭제 다시 시도" else if (state.restoring) "연결 복원 다시 시도" else "게시물 다시 가져오기") }
    if ((expanded || state.account == null) && state.active && !state.deleting && !state.checkingStorage && state.status != "연결 해제 중") TextButton(onClick = link::disconnect) {
        Text(if (state.account == null && !state.restoring) "로그인 취소" else "연결 해제")
    }
}

@Composable
internal fun InstagramPagination(link: InstagramLink, total: Int) {
    val state by link.state.collectAsStateWithLifecycle()
    if (!state.active || (total == 0 && !state.hasMore)) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Caption("게시물 ${total}건 · " + when {
                state.busy -> "수집 중"
                state.retry -> "페이지 조회 실패"
                state.hasMore -> "추가 수집 가능"
                else -> "수집 완료"
            })
        }
        if (state.hasMore || total > 0 && state.retry) {
            TextButton(enabled = !state.busy, onClick = { if (state.retry) link.retry() else link.loadMore() }) {
                Text(if (state.retry) "다음 페이지 다시 시도" else if (state.busy) "가져오는 중" else "게시물 더 보기")
            }
        }
    }
}
