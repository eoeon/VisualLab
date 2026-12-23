package com.example.visuallab.domain

import com.example.visuallab.data.source.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.UUID

class CohortRulesTest {
    private val account = UUID.randomUUID()
    private val series = UUID.randomUUID()
    private val posted = Instant.parse("2025-01-01T00:00:00Z")
    private val collected = posted.plusSeconds(200 * 3600L)

    private fun parent() = Parent(UUID.randomUUID(), account, MediaType.IMAGE, ProductType.FEED,
        posted, series, Flag.NO, Flag.NO, Flag.NO, ImageMatch.UNCONFIRMED, emptyList())

    private fun pair(parent: Parent, hours: Int, saved: Long, reach: Long, extraSeconds: Long = 0): List<Observation> {
        val time = parent.postedAt.plusSeconds(hours * 3600L + extraSeconds)
        val batch = UUID.randomUUID()
        return listOf(Metric.saved to saved, Metric.reach to reach).map { (metric, value) ->
            Observation(UUID.randomUUID(), parent.parentKey, batch, metric, "COUNT", "LIFETIME", "NONE",
                "ORGANIC", time, time, ObservationState.VALUE, value, null)
        }
    }

    private fun bundle(parents: List<Parent>, rows: List<Observation>) = SnapshotV1(1, UUID.randomUUID(),
        account, Transport.SNAPSHOT, Source.DEMO, null, collected, collected.plusSeconds(60), parents, rows)

    private fun rules(
        b: SnapshotV1, unit: DisplayUnit, filter: CohortFilter = CohortFilter(),
        confirmed: Set<UUID> = b.parents.map { it.parentKey }.toSet()
    ) = CohortRules.evaluate(b, Goal.SAVES, unit, filter, confirmed)

    @Test fun normalizedRankingReversesNumbersAndIncludesWindowEndpoints() {
        val a = parent()
        val b = parent()
        val snapshot = bundle(listOf(a, b), pair(a, 162, 5, 100) + pair(b, 174, 12, 400))
        val raw = rules(snapshot, DisplayUnit.COUNT).groups.single()
        val ratio = rules(snapshot, DisplayUnit.PER_THOUSAND).groups.single()
        assertEquals(listOf(b, a), raw.map { it.parent })
        assertEquals(listOf(a, b), ratio.map { it.parent })
        assertEquals(listOf(50.0, 30.0), ratio.map { it.metricReading!!.score.toDouble() })
        assertEquals(listOf(1, 2), ratio.map { it.rank })
    }

    @Test fun earlierObservationWinsAndNearMissDoesNotRank() {
        val a = parent()
        val b = parent()
        val rows = pair(a, 174, 10, 100) + pair(a, 162, 1, 100) + pair(b, 174, 10, 100, 1)
        val result = rules(bundle(listOf(a, b), rows), DisplayUnit.COUNT)
        assertEquals(1L, result.groups.single().single().raw!!.value)
        assertEquals(HoldReason.OBSERVATION_WINDOW, result.posts.first { it.parent == b }.hold)
        assertNull(result.groups.single().single().rank)
    }

    @Test fun zeroNumeratorWorksButUnknownOrMismatchedReachIsNeverUsed() {
        val a = parent()
        val b = parent()
        val c = parent()
        val d = parent()
        val rows = pair(a, 168, 0, 10) + pair(b, 168, 5, 0) + pair(c, 168, 4, 10)
            .map { if (it.metric == Metric.reach) it.copy(batchKey = UUID.randomUUID()) else it } +
            pair(d, 168, 1, 15).filterNot { it.metric == Metric.reach }
        val result = rules(bundle(listOf(a, b, c, d), rows), DisplayUnit.PER_THOUSAND)
        assertEquals(0.0, result.posts.first { it.parent == a }.metricReading!!.score.toDouble(), 0.0)
        assertEquals(3, result.holdCounts[HoldReason.DENOMINATOR])
        assertTrue(result.posts.filter { it.parent != a }.all { it.metricReading == null })
    }

    @Test fun tiesAndGroupBoundariesDoNotInventRank() {
        val a = parent()
        val b = parent()
        val c = parent().copy(seriesKey = UUID.randomUUID())
        val snapshot = bundle(listOf(a, b, c), pair(a, 168, 1, 10) + pair(b, 168, 2, 20) + pair(c, 168, 50, 50))
        assertTrue(rules(snapshot, DisplayUnit.PER_THOUSAND).groups.flatten().all { it.rank == null })
        val raw = rules(snapshot, DisplayUnit.COUNT)
        assertEquals(2, raw.groups.size)
        assertNull(raw.posts.first { it.parent == c }.rank)
    }

    @Test fun promotionMissingPhotosAndUnknownPeriodRemainAccessibleAsIndividuals() {
        val promoted = parent().copy(promoted = Flag.UNKNOWN)
        val unconfirmed = parent()
        val unknownPeriod = parent()
        val rows = pair(promoted, 168, 1, 100) + pair(unconfirmed, 168, 2, 100) +
            pair(unknownPeriod, 168, 3, 100).map { it.copy(period = "UNKNOWN") }
        val result = rules(bundle(listOf(promoted, unconfirmed, unknownPeriod), rows), DisplayUnit.COUNT,
            confirmed = setOf(promoted.parentKey, unknownPeriod.parentKey))
        assertTrue(result.groups.isEmpty())
        assertEquals(setOf(HoldReason.PROMOTION_UNKNOWN, HoldReason.IMAGES, HoldReason.SCOPE),
            result.posts.mapNotNull { it.hold }.toSet())
        assertTrue(result.posts.all { it.raw?.value != null })
    }

    @Test fun formatAndPostedDateFiltersUseCollectionAnchor() {
        val a = parent()
        val b = parent().copy(mediaType = MediaType.CAROUSEL_ALBUM)
        val snapshot = bundle(listOf(a, b), pair(a, 168, 1, 100) + pair(b, 168, 2, 100))
        assertEquals(a, rules(snapshot, DisplayUnit.COUNT, CohortFilter(MediaType.IMAGE)).posts.single().parent)
        assertTrue(rules(snapshot, DisplayUnit.COUNT, CohortFilter(postedDays = 7)).posts.isEmpty())
        assertEquals(2, rules(snapshot, DisplayUnit.COUNT, CohortFilter(postedDays = 9)).posts.size)
    }

    @Test fun latestHistoryKeepsZeroSeparatesMissingAndRequiresPairedPositiveReach() {
        val a = parent().copy(promoted = Flag.UNKNOWN)
        val b = parent()
        val c = parent()
        val rows = pair(a, 10, 0, 50) + pair(b, 11, 10, 0) +
            pair(c, 12, 2, 80).map {
                if (it.metric == Metric.saved) it.copy(state = ObservationState.MISSING, value = null) else it
            }
        val snapshot = bundle(listOf(a, b, c), rows)
        val latest = CohortRules.latest(snapshot, Goal.SAVES, DisplayUnit.PER_THOUSAND, CohortFilter())
        assertEquals(a, latest.first().parent)
        assertEquals(0.0, latest.first().metricReading!!.score.toDouble(), 0.0)
        assertNull(latest.first { it.parent == b }.metricReading)
        assertNull(latest.first { it.parent == c }.metricReading)
        assertEquals(Flag.UNKNOWN, latest.first().parent.promoted)
        assertTrue(rules(snapshot, DisplayUnit.COUNT).groups.isEmpty())
    }

    @Test fun ageBandsUseActualObservationAndIncludeTheFirstWeek() {
        val p = parent()
        val times = listOf(7L to ObservationAge.UNDER_THIRTY, 30L to ObservationAge.UNDER_NINETY,
            90L to ObservationAge.UNDER_180, 180L to ObservationAge.OLDER)
        assertEquals(ObservationAge.UNKNOWN, ObservationAge.of(PostEvidence(p, null, null, null)))
        assertEquals(ObservationAge.UNDER_SEVEN,
            ObservationAge.of(PostEvidence(p, pair(p, 168, 0, 1, -1).first(), null, null)))
        for ((days, expected) in times) {
            val row = pair(p, days.toInt() * 24, 0, 1).first()
            assertEquals(expected, ObservationAge.of(PostEvidence(p, row, null, null)))
        }
    }

    @Test fun goalComparisonUsesOnlyCommonParentsAndRetainsTiesAndOverlap() {
        val a = parent()
        val b = parent()
        val c = parent()
        val excluded = parent()
        val snapshot = bundle(listOf(a,b,c,excluded),
            pair(a, 168, 5, 10) + pair(b, 168, 5, 20) + pair(c, 168, 1, 5) +
                pair(excluded, 168, 100, 1).filter { it.metric == Metric.saved })
        val first = CohortRules.latest(snapshot, Goal.SAVES, DisplayUnit.COUNT, CohortFilter())
        val second = CohortRules.latest(snapshot, Goal.REACH, DisplayUnit.COUNT, CohortFilter())
        val result = compareGoals(first, second)
        assertEquals(3, result.eligible)
        assertEquals(setOf(a, b), result.first.map { it.parent }.toSet())
        assertEquals(listOf(b), result.second.map { it.parent })
        assertEquals(setOf(b.parentKey), result.overlap)
        assertTrue(compareGoals(first.take(1), second).first.isEmpty())
        assertTrue(compareGoals(first.filter { it.parent == a || it.parent == b }, second).firstAllTied)
    }
}
