package com.example.visuallab.domain

import java.time.Instant

data class ReviewedSlide(val value: Long, val ocrText: String?, val extracted: Long?, val confirmedAt: Instant)
data class SlideObservation(val observedAt: Instant, val rows: Map<Int, ReviewedSlide> = emptyMap()) {
    fun total(slides: Int): Long? {
        if (rows.keys != (0 until slides).toSet()) return null
        return try { rows.values.fold(0L) { total, row -> Math.addExact(total, row.value) } }
        catch (_: ArithmeticException) { null }
    }
}

internal fun SlideObservation.confirm(slot: Int, row: ReviewedSlide, replace: Boolean): SlideObservation? {
    require(slot >= 0 && row.value >= 0)
    val current = rows[slot]
    if (current?.value == row.value && !replace) return this
    if (current != null && !replace) return null
    return copy(rows = rows + (slot to row))
}
