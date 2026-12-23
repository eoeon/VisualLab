package com.example.visuallab.domain

import java.math.BigDecimal
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class FeatureTrendTest {
    private fun group(feature: Double?, scores: List<Int>) =
        scores.map { TrendSample(UUID.randomUUID(), feature, BigDecimal.valueOf(it.toLong())) }

    @Test fun belowMinimumAndMissingValuesSuppressStatistics() {
        val rows = group(-.1,List(9) { 0 }) + group(.1,List(10) { 2 }) +
            group(null,listOf(9)) + group(0.0,listOf(3))
        val result = FeatureTrend.evaluate(rows,0.0)
        assertEquals(TrendState.INSUFFICIENT,result.state)
        assertEquals(9,result.below.count)
        assertEquals(1,result.equal)
        assertEquals(1,result.unavailable)
        assertNull(result.below.median)
        assertTrue(result.exceptions.isEmpty())
    }

    @Test fun reportsQuartilesAndStrictCounterexampleUsingIndependentParents() {
        val below = group(.2,(0..8).toList() + 20)
        val above = group(.8,List(10) { 12 })
        val result = FeatureTrend.evaluate(below+above,.5)
        assertEquals(TrendState.STABLE,result.state)
        assertEquals(1,result.higherSide)
        assertEquals(0,result.below.median!!.compareTo(BigDecimal("4.5")))
        assertEquals(0,result.below.q1!!.compareTo(BigDecimal("2.25")))
        assertEquals(0,result.below.q3!!.compareTo(BigDecimal("6.75")))
        assertEquals(listOf(below.last().parent),result.exceptions.map { it.parent })
        val lowerRank = FeatureTrend.evaluate(group(-.2,List(10){20}) + group(.2,List(10){5}),0.0)
        assertEquals(-1,lowerRank.higherSide)
    }

    @Test fun tiesAndSingleOmissionInstabilityAreDistinct() {
        val flat = FeatureTrend.evaluate(group(-1.0,List(10) { 5 })+group(1.0,List(10) { 5 }),0.0)
        assertEquals(TrendState.TIED,flat.state)
        val below = group(-1.0,List(5) { 0 } + List(5) { 10 })
        val above = group(1.0,List(10) { 10 })
        val result = FeatureTrend.evaluate(below+above,0.0)
        assertEquals(TrendState.UNSTABLE,result.state)
        assertTrue(result.exceptions.isEmpty())
        assertEquals(0,result.higherSide)
    }

    @Test fun duplicateParentCannotSatisfySampleMinimum() {
        val one = group(-1.0,listOf(1)).single()
        val rows = List(10) { one } + group(1.0,List(10) { 2 })
        val result = FeatureTrend.evaluate(rows,0.0)
        assertEquals(0,result.below.count)
        assertEquals(TrendState.INSUFFICIENT,result.state)
    }
}
