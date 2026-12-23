package com.example.visuallab.data.source

import java.time.Instant
import java.time.Duration

object BundleValidator {
    // The emulator was measured 290 ms behind the host during an OAuth read.
    private val oauthCollectionClockSkew = Duration.ofSeconds(1)

    fun validate(bundle: SnapshotV1, now: Instant, channel: Transport): SnapshotV1 {
        requireSnapshot(bundle.transport == channel, SnapshotIssue.CHANNEL)
        requireSnapshot(if (bundle.source == Source.API) bundle.apiVersion == "v27.0"
            else bundle.apiVersion == null && channel == Transport.SNAPSHOT)
        requireSnapshot(bundle.expiresAt > now, SnapshotIssue.EXPIRED)
        val latestCollection = if (channel == Transport.OAUTH) now.plus(oauthCollectionClockSkew) else now
        requireSnapshot(bundle.collectedAt <= latestCollection && bundle.expiresAt > bundle.collectedAt &&
            bundle.expiresAt <= bundle.collectedAt.plusSeconds(1800), SnapshotIssue.TIME)
        requireSnapshot(bundle.parents.isNotEmpty())
        val parentById = bundle.parents.associateBy { it.parentKey }
        unique(bundle.parents.map { it.parentKey })
        unique(bundle.parents.flatMap { it.children }.map { it.childKey })
        requireSnapshot(bundle.parents.flatMap { it.children }.none { it.childKey in parentById },
            SnapshotIssue.RELATION)

        for (parent in bundle.parents) {
            requireSnapshot(parent.accountKey == bundle.accountKey, SnapshotIssue.RELATION)
            requireSnapshot(parent.postedAt <= bundle.collectedAt, SnapshotIssue.TIME)
            val children = parent.children
            requireSnapshot(if (parent.mediaType == MediaType.CAROUSEL_ALBUM) children.size >= 2
                else children.isEmpty(), SnapshotIssue.RELATION)
            requireSnapshot(children.all {
                it.parentKey == parent.parentKey && it.mediaType != MediaType.CAROUSEL_ALBUM
            }, SnapshotIssue.RELATION)
            requireSnapshot(children.map { it.responsePosition }.sorted() == children.indices.toList(),
                SnapshotIssue.ORDER)
            if (parent.imageMatch == ImageMatch.UNCONFIRMED) {
                requireSnapshot(children.all { it.displayPosition == null && it.localImageKey == null },
                    SnapshotIssue.ORDER)
            } else {
                requireSnapshot(children.isNotEmpty() && children.all { it.localImageKey != null } &&
                    children.mapNotNull { it.displayPosition }.sorted() == children.indices.toList(),
                    SnapshotIssue.ORDER)
            }
        }

        unique(bundle.observations.map { it.observationKey })
        unique(bundle.observations.map {
            listOf(it.parentKey, it.metric, it.period, it.breakdown, it.scope, it.observedAt)
        })
        for (obs in bundle.observations) {
            val parent = parentById[obs.parentKey] ?: throw SnapshotException(SnapshotIssue.RELATION)
            requireSnapshot(obs.observedAt >= parent.postedAt && obs.observedAt <= obs.collectedAt &&
                obs.collectedAt <= bundle.collectedAt, SnapshotIssue.TIME)
            requireSnapshot(obs.unit == if (obs.metric == Metric.reach) "ACCOUNTS" else "COUNT")
            requireSnapshot(obs.period in setOf("LIFETIME", "UNKNOWN") && obs.breakdown == "NONE" &&
                obs.scope in setOf("ORGANIC", "UNKNOWN"))
        }
        requireSnapshot(bundle.observations.groupBy { it.batchKey }.values.all { group ->
            group.all { it.parentKey == group.first().parentKey &&
                it.observedAt == group.first().observedAt && it.collectedAt == group.first().collectedAt }
        }, SnapshotIssue.RELATION)
        return bundle
    }

    private fun <T> unique(keys: List<T>) = requireSnapshot(keys.toSet().size == keys.size, SnapshotIssue.DUPLICATE)
}
