package com.example.visuallab.domain

import com.example.visuallab.data.source.*
import java.math.BigDecimal
import java.math.MathContext
import java.time.Duration
import java.time.Instant
import java.util.UUID

enum class Goal(val label: String, val metric: Metric) {
    REACH("도달", Metric.reach), SAVES("저장", Metric.saved), SHARES("공유", Metric.shares),
    VISITS("프로필 방문", Metric.profile_visits), FOLLOWS("팔로우", Metric.follows)
}

enum class DisplayUnit(val label: String) { COUNT("누적 수치"), PER_THOUSAND("도달 1,000당") }

data class CohortFilter(
    val format: MediaType? = null,
    val postedDays: Long? = null,
    val targetHours: Long = 168,
    val toleranceHours: Long = 6,
    val seriesKey: UUID? = null
)

enum class HoldReason(val label: String) {
    PROMOTION_UNKNOWN("홍보·협찬 미확인"), PAID("홍보·협찬 포함"),
    REPOST("재게시 또는 상태 미확인"), IMAGES("사진·순서 미확인"),
    SERIES("연재 미확인"), OBSERVATION_WINDOW("경과 시간 불일치"),
    VALUE("목표 수치 결측·오류·미지원"), SCOPE("집계 범위·기간 미확인"),
    DENOMINATOR("같은 관측 묶음의 양수 도달 없음")
}

data class GoalReading(val observation: Observation, val reach: Long?, val score: BigDecimal)
data class PostEvidence(
    val parent: Parent, val raw: Observation?, val metricReading: GoalReading?,
    val hold: HoldReason?, val rank: Int? = null
)

data class CohortResult(val posts: List<PostEvidence>, val groups: List<List<PostEvidence>>) {
    val holdCounts get() = posts.mapNotNull { it.hold }.groupingBy { it }.eachCount()
}

object CohortRules {
    fun latest(bundle: SnapshotV1, goal: Goal, unit: DisplayUnit, filter: CohortFilter): List<PostEvidence> {
        val byParent = bundle.observations.groupBy(Observation::parentKey)
        val dateCut = filter.postedDays?.let { bundle.collectedAt.minus(Duration.ofDays(it)) }
        return bundle.parents.asSequence()
            .filter { filter.format == null || it.mediaType == filter.format }
            .filter { filter.seriesKey == null || it.seriesKey == filter.seriesKey }
            .filter { dateCut == null || it.postedAt >= dateCut }
            .map { parent ->
                val rows = byParent[parent.parentKey].orEmpty()
                val row = rows.filter { it.metric == goal.metric && it.observedAt >= parent.postedAt }
                    .maxWithOrNull(compareBy({ it.observedAt }, { it.collectedAt }, { it.observationKey }))
                PostEvidence(parent, row, row?.let {
                    reading(it, rows, if (goal == Goal.REACH) DisplayUnit.COUNT else unit)
                }, null)
            }.sortedWith(compareByDescending<PostEvidence> { it.metricReading?.score }
                .thenByDescending { it.parent.postedAt }.thenBy { it.parent.parentKey }).toList()
    }

    fun evaluate(
        bundle: SnapshotV1, goal: Goal, unit: DisplayUnit, filter: CohortFilter,
        imageConfirmed: Set<UUID>
    ): CohortResult {
        val effectiveUnit = if (goal == Goal.REACH) DisplayUnit.COUNT else unit
        val byParent = bundle.observations.groupBy(Observation::parentKey)
        val dateCut = filter.postedDays?.let { bundle.collectedAt.minus(Duration.ofDays(it)) }
        val posts = bundle.parents.asSequence()
            .filter { filter.format == null || it.mediaType == filter.format }
            .filter { filter.seriesKey == null || it.seriesKey == filter.seriesKey }
            .filter { dateCut == null || it.postedAt >= dateCut }
            .sortedWith(compareByDescending<Parent> { it.postedAt }.thenBy { it.parentKey })
            .map { parent -> evaluatePost(parent, byParent[parent.parentKey].orEmpty(), goal, effectiveUnit,
                filter, parent.parentKey in imageConfirmed) }.toList()
        val groups = posts.filter { it.hold == null }.groupBy { post ->
            val row = checkNotNull(post.metricReading).observation
            listOf(post.parent.accountKey, post.parent.mediaType, post.parent.productType, post.parent.seriesKey,
                row.period, row.breakdown, row.scope)
        }.values.map { rank(it) }
        val ranked = groups.flatten().associateBy { it.parent.parentKey }
        return CohortResult(posts.map { ranked[it.parent.parentKey] ?: it }, groups)
    }

    private fun evaluatePost(
        parent: Parent, rows: List<Observation>, goal: Goal, unit: DisplayUnit, filter: CohortFilter,
        confirmed: Boolean
    ): PostEvidence {
        val goalRows = rows.filter { it.metric == goal.metric && it.observedAt >= parent.postedAt }
        val latest = goalRows.maxWithOrNull(compareBy({ it.observedAt }, { it.collectedAt }))
        val center = parent.postedAt.plus(Duration.ofHours(filter.targetHours))
        val tolerance = Duration.ofHours(filter.toleranceHours)
        val matching = goalRows.filter { Duration.between(center, it.observedAt).abs() <= tolerance }
            .minWithOrNull(compareBy({ Duration.between(center, it.observedAt).abs() }, { it.observedAt },
                { it.collectedAt }, { it.observationKey }))
        val matchedValue = matching?.let { reading(it, rows, unit) }
        val hold = when {
            parent.mediaType == MediaType.VIDEO || parent.children.any { it.mediaType != MediaType.IMAGE } ->
                HoldReason.IMAGES
            parent.promoted == Flag.YES || parent.sponsored == Flag.YES -> HoldReason.PAID
            parent.promoted != Flag.NO || parent.sponsored != Flag.NO -> HoldReason.PROMOTION_UNKNOWN
            parent.reposted != Flag.NO -> HoldReason.REPOST
            !confirmed -> HoldReason.IMAGES
            parent.seriesKey == null -> HoldReason.SERIES
            matching == null -> if (latest == null) HoldReason.VALUE else HoldReason.OBSERVATION_WINDOW
            matching.state != ObservationState.VALUE -> HoldReason.VALUE
            matching.period != "LIFETIME" || matching.scope == "UNKNOWN" -> HoldReason.SCOPE
            matchedValue == null -> HoldReason.DENOMINATOR
            else -> null
        }
        val observation = if (hold == null) matching else latest
        return PostEvidence(parent, observation, observation?.let { reading(it, rows, unit) }, hold)
    }

    private fun reading(row: Observation, rows: List<Observation>, unit: DisplayUnit): GoalReading? {
        val value = row.value?.takeIf { row.state == ObservationState.VALUE && it >= 0 } ?: return null
        if (unit == DisplayUnit.COUNT) return GoalReading(row, null, BigDecimal.valueOf(value))
        val reach = rows.singleOrNull {
            it.metric == Metric.reach && it.parentKey == row.parentKey && it.batchKey == row.batchKey &&
                it.observedAt == row.observedAt && it.collectedAt == row.collectedAt &&
                it.period == row.period && it.breakdown == row.breakdown && it.scope == row.scope &&
                it.state == ObservationState.VALUE
        }?.value?.takeIf { it > 0 } ?: return null
        return GoalReading(row, reach, BigDecimal.valueOf(value).movePointRight(3)
            .divide(BigDecimal.valueOf(reach), MathContext(44)))
    }

    private fun rank(posts: List<PostEvidence>): List<PostEvidence> {
        val sorted = posts.sortedWith(compareByDescending<PostEvidence> { it.metricReading!!.score }
            .thenByDescending { it.parent.postedAt }.thenBy { it.parent.parentKey })
        if (sorted.size < 2 || sorted.first().metricReading!!.score.compareTo(sorted.last().metricReading!!.score) == 0) {
            return sorted
        }
        var currentRank = 1
        return sorted.mapIndexed { i, post ->
            if (i > 0 && post.metricReading!!.score.compareTo(sorted[i - 1].metricReading!!.score) != 0) {
                currentRank = i + 1
            }
            post.copy(rank = currentRank)
        }
    }
}
