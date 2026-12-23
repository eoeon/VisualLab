package com.example.visuallab.data.source

import java.time.Instant
import java.util.UUID

enum class Transport { SNAPSHOT, OAUTH }
enum class Source { API, DEMO }
enum class Flag { YES, NO, UNKNOWN }
enum class MediaType { IMAGE, CAROUSEL_ALBUM, VIDEO }
enum class ProductType { FEED, REELS, STORY, UNKNOWN }
enum class Metric {
    views, reach, likes, comments, shares, saved, reposts, total_interactions,
    profile_activity, profile_visits, follows
}
enum class ObservationState { VALUE, MISSING, UNSUPPORTED, ERROR, PENDING }
enum class Reason { EMPTY, MEDIA_UNSUPPORTED, REQUEST_FAILED, INVALID_VALUE, NEEDS_CONFIRMATION }
enum class ImageMatch { UNCONFIRMED, CONFIRMED }

data class SnapshotV1(
    val schemaVersion: Int, val bundleKey: UUID, val accountKey: UUID, val transport: Transport,
    val source: Source, val apiVersion: String?, val collectedAt: Instant, val expiresAt: Instant,
    val parents: List<Parent>, val observations: List<Observation>
)
data class Parent(
    val parentKey: UUID, val accountKey: UUID, val mediaType: MediaType, val productType: ProductType,
    val postedAt: Instant, val seriesKey: UUID?, val promoted: Flag, val sponsored: Flag,
    val reposted: Flag, val imageMatch: ImageMatch, val children: List<Child>
) {
    val cover: Child? get() = children.firstOrNull { it.displayPosition == 0 }
}
data class Child(
    val childKey: UUID, val parentKey: UUID, val mediaType: MediaType,
    val responsePosition: Int, val displayPosition: Int?, val localImageKey: UUID?
)
data class Observation(
    val observationKey: UUID, val parentKey: UUID, val batchKey: UUID, val metric: Metric,
    val unit: String, val period: String, val breakdown: String, val scope: String,
    val observedAt: Instant, val collectedAt: Instant, val state: ObservationState,
    val value: Long?, val reason: Reason?
)

enum class SnapshotIssue {
    FORMAT, CONTENT_TYPE, SIZE, VERSION, RELATION, ORDER, DUPLICATE, TIME, EXPIRED, CHANNEL, READ,
    SESSION_ACCOUNT, SESSION_EXPIRY, SESSION_CONFLICT
}
class SnapshotException(val issue: SnapshotIssue) : IllegalArgumentException(issue.name)
internal fun requireSnapshot(condition: Boolean, issue: SnapshotIssue = SnapshotIssue.FORMAT) {
    if (!condition) throw SnapshotException(issue)
}
