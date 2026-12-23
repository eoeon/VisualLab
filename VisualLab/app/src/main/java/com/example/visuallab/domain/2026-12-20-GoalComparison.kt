package com.example.visuallab.domain

import com.example.visuallab.data.source.Flag
import com.example.visuallab.data.source.Parent
import java.time.Duration
import java.util.UUID

enum class DiscoverMode(val label: String) {
    HISTORY("과거 성과"), SIMILAR("유사 조건"), STRICT("엄격 비교")
}

enum class ObservationAge(val label: String, private val endDay: Long) {
    UNDER_SEVEN("7일 미만", 7), UNDER_THIRTY("7~29일", 30),
    UNDER_NINETY("30~89일", 90), UNDER_180("90~179일", 180),
    OLDER("180일 이상", Long.MAX_VALUE), UNKNOWN("관측 없음", Long.MAX_VALUE);

    companion object {
        fun of(post: PostEvidence): ObservationAge {
            val observed = post.raw?.observedAt ?: return UNKNOWN
            val age = Duration.between(post.parent.postedAt, observed)
            return if (age.isNegative) UNKNOWN else entries.first { age.toDays() < it.endDay }
        }
    }
}

data class PostContext(val promoted: Flag, val sponsored: Flag, val reposted: Flag, val seriesKey: UUID?) {
    fun applyTo(parent: Parent) =
        parent.copy(promoted = promoted, sponsored = sponsored, reposted = reposted, seriesKey = seriesKey)

    companion object {
        fun from(parent: Parent) = PostContext(parent.promoted, parent.sponsored, parent.reposted, parent.seriesKey)
    }
}

data class GoalComparison(
    val eligible: Int,
    val first: List<PostEvidence>,
    val second: List<PostEvidence>,
    val firstAllTied: Boolean,
    val secondAllTied: Boolean
) {
    val overlap = first.map { it.parent.parentKey }.toSet().intersect(second.map { it.parent.parentKey }.toSet())
}

fun compareGoals(first: List<PostEvidence>, second: List<PostEvidence>): GoalComparison {
    val secondByParent = second.filter { it.metricReading != null }.associateBy { it.parent.parentKey }
    val pairs = first.distinctBy { it.parent.parentKey }.mapNotNull { a ->
        if (a.metricReading == null) null else secondByParent[a.parent.parentKey]?.let { a to it }
    }
    val (a, b) = pairs.unzip()
    fun leaders(posts: List<PostEvidence>): Pair<List<PostEvidence>, Boolean> {
        if (posts.size < 2) return emptyList<PostEvidence>() to false
        val best = posts.maxOf { checkNotNull(it.metricReading).score }
        val top = posts.filter { checkNotNull(it.metricReading).score.compareTo(best) == 0 }
        return if (top.size == posts.size) emptyList<PostEvidence>() to true else top to false
    }
    val (topA, tieA) = leaders(a)
    val (topB, tieB) = leaders(b)
    return GoalComparison(pairs.size, topA, topB, tieA, tieB)
}
