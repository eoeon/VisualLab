package com.example.visuallab.domain

import com.example.visuallab.analysis.PhotoFingerprint
import com.example.visuallab.analysis.Similarity
import org.junit.Assert.*
import org.junit.Test

class SequenceRulesTest {
    private fun slot(id: String, hash: String = id, y: Double = .2, s: Double = .3,
                     colors: List<Double> = listOf(1.0, 0.0), dHash: Long = 0) =
        SequenceSlot(id, SequencePhoto("android", PhotoFingerprint(hash, colors, dHash), y, s))

    @Test fun reorderReusesPairsAndUpdatesDirectedNeighbors() {
        var compares = 0
        val engine = SequenceEngine { a, b -> compares++; Similarity.compare(a, b) }
        val a = slot("A")
        val b = slot("B", y = .8, s = .9, colors = listOf(.5, .5))
        val c = slot("C", y = .5, s = .2, colors = listOf(0.0, 1.0))
        val original = engine.evaluate(listOf(a, b, c))
        val reordered = engine.evaluate(listOf(c, a, b))
        assertEquals(3, compares)
        assertSame(original.pairs, reordered.pairs)
        assertSame(original.summary, reordered.summary)
        assertEquals(.6, original.neighbors[0]!!.luminanceDelta, .001)
        assertEquals(-.3, reordered.neighbors[0]!!.luminanceDelta, .001)
        assertEquals(.1, reordered.neighbors[0]!!.saturationDelta, .001)
        assertEquals(.5, original.neighbors[0]!!.colorChange, .001)
        assertEquals(1.0, reordered.neighbors[0]!!.colorChange, .001)
    }

    @Test fun replacingAndAddingOnlyCompareAffectedPairs() {
        var compares = 0
        val engine = SequenceEngine { a, b -> compares++; Similarity.compare(a, b) }
        val a = slot("A")
        val b = slot("B")
        val c = slot("C")
        val original = engine.evaluate(listOf(a, b, c))
        val replaced = engine.evaluate(listOf(a, b.copy(photo = slot("B2", y = .9).photo), c))
        assertEquals(5, compares)
        assertSame(original.pairs.first { it.first == "A" && it.second == "C" },
            replaced.pairs.first { it.first == "A" && it.second == "C" })
        engine.evaluate(listOf(a, c))
        assertEquals(5, compares)
        assertEquals(3, engine.evaluate(listOf(a, c, slot("D"))).pairs.size)
        assertEquals(7, compares)
    }

    @Test fun missingMiddleNeverBridgesTransitionsOrProducesPartialAggregate() {
        val report = SequenceEngine().evaluate(listOf(slot("A"), SequenceSlot("B", null), slot("C")))
        assertEquals(listOf<Neighbor?>(null, null), report.neighbors)
        assertEquals(1, report.pairs.size)
        assertNull(report.summary)
        assertNull(SequenceEngine().evaluate(listOf(slot("A"))).summary)
    }

    @Test fun sameFileAndColorAndPerceptualDistanceRemainIndependent() {
        val report = SequenceEngine().evaluate(listOf(slot("A"), slot("B", hash = "A"),
            slot("C", dHash = -1), slot("D", colors = listOf(0.0, 1.0))))
        assertTrue(report.pairs.first().comparison.sameFile)
        val highColor = report.pairs.first { it.first == "A" && it.second == "C" }.comparison
        assertFalse(highColor.sameFile)
        assertEquals(1.0, highColor.colorIntersection, .001)
        assertEquals(64, highColor.hammingDistance)
        val lowColor = report.pairs.first { it.first == "A" && it.second == "D" }.comparison
        assertEquals(0.0, lowColor.colorIntersection, .001)
        assertEquals(0, lowColor.hammingDistance)
    }
}
