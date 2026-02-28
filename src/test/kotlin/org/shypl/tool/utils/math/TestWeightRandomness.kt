package org.shypl.tool.utils.math

import kotlin.test.Test
import kotlin.test.assertFailsWith

class TestWeightRandomness {

    @Test
    fun testSizeMismatchIntArray() {
        assertFailsWith<IllegalArgumentException> {
            WeightRandomness(listOf("A", "B"), intArrayOf(1))
        }
    }

    @Test
    fun testSizeMismatchList() {
        assertFailsWith<IllegalArgumentException> {
            WeightRandomness(listOf("A"), listOf(1, 2))
        }
    }

    @Test
    fun testValidSizes() {
        val wr = WeightRandomness(listOf("A", "B"), intArrayOf(1, 1))
        wr.get()
    }
}
