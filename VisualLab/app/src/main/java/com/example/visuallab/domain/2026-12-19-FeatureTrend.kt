package com.example.visuallab.domain

import java.math.BigDecimal
import java.util.UUID

enum class TrendFeature(val label: String, val splitLabel: String, val threshold: Double = 0.0) {
    LUMINANCE("표지 밝기 차이", "표지 평균 휘도 − 내부 평균"),
    SATURATION("표지 채도 차이", "표지 채도 − 내부 평균"),
    CONTRAST("표지 대비 차이", "표지 대비 − 내부 평균"),
    COLOR_DIVERSITY("표지 색상 다양성 차이", "표지 색상 엔트로피 − 내부 평균"),
    FACE_COVERAGE("표지 얼굴 영역 차이", "검출 사각형 점유율의 표지와 내부 평균 차이"),
    COLOR_SIMILARITY("표지와 내부 색상 유사도", "히스토그램 교집합 평균 · 탐색 기준 0.50", .5)
}

internal data class TrendSample(val parent: UUID, val feature: Double?, val score: BigDecimal)
internal enum class TrendState { INSUFFICIENT, TIED, UNSTABLE, STABLE }
internal data class TrendSummary(val count: Int, val median: BigDecimal?, val q1: BigDecimal?, val q3: BigDecimal?)
internal data class TrendResult(
    val below: TrendSummary, val above: TrendSummary, val equal: Int, val unavailable: Int,
    val state: TrendState, val higherSide: Int = 0, val exceptions: List<TrendSample> = emptyList()
)

internal object FeatureTrend {
    private const val minimum = 10

    fun evaluate(samples: List<TrendSample>, threshold: Double): TrendResult {
        val independent = samples.groupBy { it.parent }.values.mapNotNull { it.singleOrNull() }
        val complete = independent.filter { it.feature?.isFinite() == true }
        val below = complete.filter { it.feature!! < threshold }.sortedBy { it.score }
        val above = complete.filter { it.feature!! > threshold }.sortedBy { it.score }
        val equal = complete.size - below.size - above.size
        val unavailable = samples.size - complete.size
        val sufficient = below.size >= minimum && above.size >= minimum
        val low = summary(below, sufficient)
        val high = summary(above, sufficient)
        val basic = TrendResult(low, high, equal, unavailable, TrendState.INSUFFICIENT)
        if (!sufficient) return basic

        val direction = high.median!!.compareTo(low.median!!)
        if (direction == 0) return basic.copy(state = TrendState.TIED)
        // For sorted observations, leave-one-out medians are monotone in the omitted index.
        // Comparing both endpoint omissions on each side covers every possible single omission.
        val lowScores = below.map { it.score }
        val highScores = above.map { it.score }
        val omittedLow = listOf(lowScores.drop(1), lowScores.dropLast(1))
        val omittedHigh = listOf(highScores.drop(1), highScores.dropLast(1))
        val stable = omittedLow.all { high.median.compareTo(quantile(it, 50)) == direction } &&
            omittedHigh.all { quantile(it, 50).compareTo(low.median) == direction }
        if (!stable) return basic.copy(state = TrendState.UNSTABLE)

        val worse = if (direction > 0) below else above
        val oppositeMedian = if (direction > 0) high.median else low.median
        return basic.copy(state = TrendState.STABLE, higherSide = direction,
            exceptions = worse.filter { it.score > oppositeMedian }.sortedByDescending { it.score })
    }

    private fun summary(sorted: List<TrendSample>, visible: Boolean): TrendSummary {
        val scores = sorted.map { it.score }
        return TrendSummary(scores.size, quantile(scores, 50).takeIf { visible },
            quantile(scores, 25).takeIf { visible }, quantile(scores, 75).takeIf { visible })
    }

    private fun quantile(sorted: List<BigDecimal>, percentile: Int): BigDecimal {
        if (sorted.isEmpty()) return BigDecimal.ZERO
        val position = (sorted.size - 1) * percentile
        val left = position / 100
        val fraction = BigDecimal.valueOf((position % 100).toLong(), 2)
        val right = (left + 1).coerceAtMost(sorted.lastIndex)
        return sorted[left] + (sorted[right] - sorted[left]) * fraction
    }
}
