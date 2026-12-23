package com.example.visuallab.domain

import org.junit.Assert.*
import org.junit.Test

class CarouselChoiceTest {
    @Test fun coverFirstPreservesOthersAndSupportsReturnFromCompose() {
        val source = listOf("A", "B", "C")
        val ready = source.toSet()
        val choice = CarouselChoice<String>().toggle("A").toggle("B").chooseCover("C")
        val initial = choice.ordered(source, ready)!!
        assertEquals(listOf("C", "A", "B"), initial)
        assertEquals(listOf("B", "C", "A"), choice.chooseCover("B").ordered(initial, ready))
    }

    @Test fun missingCoverAndTooFewPhotosPreventConfirmation() {
        val candidates = listOf("A", "B", "C")
        assertNull(CarouselChoice<String>().ordered(candidates, candidates.toSet()))
        assertNull(CarouselChoice<String>().chooseCover("A").ordered(candidates, candidates.toSet()))
        val two = CarouselChoice<String>().chooseCover("A").toggle("C")
        assertNull(two.toggle("A").ordered(candidates, candidates.toSet()))
        assertNull(two.ordered(candidates, setOf("A", "B")))
        assertNull(two.ordered(listOf("A", "B"), candidates.toSet()))
        assertEquals(listOf("A", "C"), two.ordered(candidates, candidates.toSet()))
    }
}
