package com.example.visuallab.ui.discover

import com.example.visuallab.data.source.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.UUID

class DiscoverDataTest {
    @Test fun mappingRequiresEachVerifiedPosition() {
        val initial = OrderedPhotos()
        assertNull(initial.confirm(2))
        assertNull(initial.confirm(0))
        assertFalse(initial.confirmed)
    }

    @Test fun parentMetricsPreserveZeroAndStayOnParent() {
        val parent = UUID.randomUUID()
        val otherParent = UUID.randomUUID()
        val time = Instant.parse("2025-03-19T08:00:00Z")
        fun row(id: UUID, metric: Metric, state: ObservationState, number: Long?, at: Instant = time) =
            Observation(UUID.randomUUID(), id, UUID.randomUUID(), metric, "COUNT",
                "LIFETIME", "NONE", "UNKNOWN", at, at, state, number, null)

        val snapshot = SnapshotV1(1, UUID.randomUUID(), UUID.randomUUID(), Transport.SNAPSHOT,
            Source.DEMO, null, time, time.plusSeconds(60), emptyList(), listOf(
                row(parent, Metric.saved, ObservationState.VALUE, 0),
                row(parent, Metric.saved, ObservationState.VALUE, 41, time.minusSeconds(1)),
                row(otherParent, Metric.saved, ObservationState.VALUE, 99),
                row(parent, Metric.views, ObservationState.UNSUPPORTED, null),
                row(parent, Metric.follows, ObservationState.ERROR, null)))
        val rows = snapshot.latestMetrics(parent)
        assertEquals("0", rows[Metric.saved].displayValue())
        assertEquals("미지원", rows[Metric.views].displayValue())
        assertEquals("결측", rows[Metric.shares].displayValue())
        assertEquals("조회 오류", rows[Metric.follows].displayValue())
        assertEquals("99", snapshot.latestMetrics(otherParent)[Metric.saved].displayValue())
    }
}
