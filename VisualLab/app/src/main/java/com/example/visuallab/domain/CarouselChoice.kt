package com.example.visuallab.domain

data class CarouselChoice<T>(val included: Set<T> = emptySet(), val cover: T? = null) {
    fun toggle(item: T): CarouselChoice<T> =
        if (item in included) copy(included = included - item, cover = cover.takeUnless { it == item })
        else copy(included = included + item)

    fun chooseCover(item: T): CarouselChoice<T> = copy(included = included + item, cover = item)

    fun ordered(candidates: List<T>, ready: Set<T>): List<T>? {
        val first = cover ?: return null
        if (first !in included || included.size < 2 || !ready.containsAll(included)) return null
        val rest = candidates.distinct().filter { it in included && it != first }
        return (listOf(first) + rest).takeIf { it.size == included.size }
    }
}
