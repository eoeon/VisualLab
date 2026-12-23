package com.example.visuallab.data

import com.example.visuallab.data.source.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.InputStream
import java.time.Duration
import java.time.Instant

enum class ImportResult { LOADED, ALREADY_LOADED, REPLACE_REQUIRED }

class InsightRepository(
    private val scope: CoroutineScope,
    private val clock: () -> Instant = Instant::now
) {
    private val active = MutableStateFlow<SnapshotV1?>(null)
    val session = active.asStateFlow()
    private var timer: Job? = null
    @Volatile internal var remote: RemoteSession? = null
        private set

    @Synchronized
    internal fun connect(bundle: SnapshotV1, link: RemoteSession) {
        requireSnapshot(bundle.accountKey == link.account, SnapshotIssue.SESSION_ACCOUNT)
        requireSnapshot(bundle.expiresAt == link.expires, SnapshotIssue.SESSION_EXPIRY)
        requireSnapshot(active.value == null || remote === link, SnapshotIssue.SESSION_CONFLICT)
        BundleValidator.validate(bundle, clock(), Transport.OAUTH)
        val old = remote
        remote = link
        try { apply(bundle, Transport.OAUTH, replace = true) }
        catch (e: Exception) { remote = old; throw e }
    }

    @Synchronized
    internal fun revokeIfCurrent(link: RemoteSession) {
        if (remote === link) discard()
    }

    @Synchronized
    internal fun appendPage(page: SnapshotV1, link: RemoteSession): SnapshotV1 {
        val previous = checkNotNull(active.value)
        requireSnapshot(remote === link && page.bundleKey == previous.bundleKey, SnapshotIssue.SESSION_CONFLICT)
        requireSnapshot(page.accountKey == previous.accountKey, SnapshotIssue.SESSION_ACCOUNT)
        requireSnapshot(page.expiresAt == previous.expiresAt, SnapshotIssue.SESSION_EXPIRY)
        requireSnapshot(page.source == previous.source && page.apiVersion == previous.apiVersion &&
            page.schemaVersion == previous.schemaVersion && page.transport == previous.transport)
        val now = clock()
        BundleValidator.validate(page, now, Transport.OAUTH)
        val parents = previous.parents.associateBy { it.parentKey }
        val rows = previous.observations.associateBy { it.observationKey }
        val replay = page.parents.any { it.parentKey in parents }
        if (replay) {
            requireSnapshot(page.parents.all { parents[it.parentKey] == it } &&
                page.observations.all { rows[it.observationKey] == it }, SnapshotIssue.DUPLICATE)
            return previous
        }
        val combined = previous.copy(collectedAt = maxOf(previous.collectedAt, page.collectedAt),
            parents = previous.parents + page.parents, observations = previous.observations + page.observations)
        BundleValidator.validate(combined, now, Transport.OAUTH)
        active.value = combined
        return combined
    }
    @Volatile var expired = false
        private set

    fun read(input: InputStream, transport: Transport): SnapshotV1 =
        BundleValidator.validate(SnapshotReader.read(input), clock(), transport)

    @Synchronized
    fun apply(bundle: SnapshotV1, transport: Transport, replace: Boolean = false): ImportResult {
        val now = clock()
        if (remote != null) require(transport == Transport.OAUTH && remote?.account == bundle.accountKey)
        BundleValidator.validate(bundle, now, transport)
        val previous = active.value?.takeIf { it.expiresAt > now }
        if (previous?.bundleKey == bundle.bundleKey) {
            require(previous == bundle) { "Conflicting bundle key" }
            return ImportResult.ALREADY_LOADED
        }
        if (previous != null && !replace) return ImportResult.REPLACE_REQUIRED
        timer?.cancel()
        expired = false
        active.value = bundle
        timer = scope.launch {
            delay(Duration.between(now, bundle.expiresAt).toMillis().coerceAtLeast(0))
            expire(bundle)
        }
        return ImportResult.LOADED
    }

    @Synchronized
    fun discard() {
        remote = null
        timer?.cancel()
        expired = false
        active.value = null
    }

    @Synchronized
    fun expireIfNeeded() {
        active.value?.takeIf { it.expiresAt <= clock() }?.let { expire(it) }
    }

    @Synchronized
    private fun expire(bundle: SnapshotV1) {
        if (active.value?.bundleKey != bundle.bundleKey) return
        remote = null
        timer?.cancel()
        expired = true
        active.value = null
    }
}
