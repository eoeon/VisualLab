package com.example.visuallab.domain

import com.example.visuallab.analysis.PhotoFingerprint
import com.example.visuallab.analysis.PhotoSimilarity
import com.example.visuallab.analysis.Similarity

data class SequencePhoto(
    val version: String, val fingerprint: PhotoFingerprint, val luminance: Double, val saturation: Double
)
data class SequenceSlot(val id: String, val photo: SequencePhoto?)
data class Neighbor(
    val from: String, val to: String, val luminanceDelta: Double, val saturationDelta: Double, val colorChange: Double
)
data class PhotoPair(val first: String, val second: String, val comparison: PhotoSimilarity)
data class PairSummary(val averageColor: Double, val minimumColor: Double, val brightnessSpan: Double) {
    val colorDiversity: Double get() = 1 - averageColor
}
data class SequenceReport(val neighbors: List<Neighbor?>, val pairs: List<PhotoPair>, val summary: PairSummary?)

/** Scoped to the open draft. Stable keys let reorder reuse every unordered pair. */
class SequenceEngine(
    private val compare: (PhotoFingerprint, PhotoFingerprint) -> PhotoSimilarity = Similarity::compare
) {
    private data class PairKey(val first: SequenceSlot, val second: SequenceSlot)
    private var cached = emptyMap<PairKey, PhotoPair>()
    private var previousInputs: List<SequenceSlot>? = null
    private var pairs = emptyList<PhotoPair>()
    private var summary: PairSummary? = null

    fun evaluate(slots: List<SequenceSlot>): SequenceReport {
        val canonical = slots.sortedBy { it.id }
        if (canonical != previousInputs) {
            val ready = canonical.filter { it.photo != null }
            val next = mutableMapOf<PairKey, PhotoPair>()
            ready.forEachIndexed { i, a ->
                for (b in ready.drop(i + 1)) {
                    val key = PairKey(a, b)
                    next[key] = cached[key] ?: PhotoPair(a.id, b.id,
                        compare(a.photo!!.fingerprint, b.photo!!.fingerprint))
                }
            }
            cached = next
            pairs = next.values.toList()
            summary = if (ready.size != slots.size || pairs.isEmpty()) null else {
                val brightness = ready.map { it.photo!!.luminance }
                PairSummary(pairs.map { it.comparison.colorIntersection }.average(),
                    pairs.minOf { it.comparison.colorIntersection }, brightness.max() - brightness.min())
            }
            previousInputs = canonical
        }
        val neighbors = slots.zipWithNext { from, to ->
            val a = from.photo
            val b = to.photo
            if (a == null || b == null) null else {
                val key = if (from.id < to.id) PairKey(from, to) else PairKey(to, from)
                Neighbor(from.id, to.id, b.luminance - a.luminance, b.saturation - a.saturation,
                    1 - cached.getValue(key).comparison.colorIntersection)
            }
        }
        return SequenceReport(neighbors, pairs, summary)
    }
}
