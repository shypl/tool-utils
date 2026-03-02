package org.shypl.tool.utils.math

import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier
import kotlin.collections.listOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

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
	
	@Test
	fun testZeroTotalWeight() {
		assertFailsWith<IllegalArgumentException> {
			WeightRandomness(listOf("A"), intArrayOf(0))
		}
	}
	
	@Test
	fun testNegativeWeight() {
		assertFailsWith<IllegalArgumentException> {
			WeightRandomness(listOf("A"), intArrayOf(-1))
		}
	}
	
	@Test
	fun testConstructorsAndEntries() {
		val fromList = WeightRandomness(listOf("A", "B"), listOf(1, 2))
		assertEquals(2, fromList.values.size)
		assertNotNull(fromList.weights)
		assertEquals(mapOf("A" to 1, "B" to 2), fromList.entries)
		
		val fromPairs = WeightRandomness(listOf("A" to 1, "B" to 2))
		assertEquals(2, fromPairs.entries.size)
		
		val fromMap = WeightRandomness(mapOf("A" to 2, "B" to 3))
		assertEquals(2, fromMap.entries.size)
		
		assertEquals(2, mapOf("A" to 1, "B" to 2).randomize().entries.size)
		assertEquals(2, listOf("A" to 1, "B" to 2).randomize().entries.size)
	}
	
	@Test
	fun testWeightRandomizerFixedAndDynamic() {
		val fixed = WeightRandomizer.Fixed(intArrayOf(1, 2))
		assertEquals(2, fixed.size)
		repeat(100) {
			assertTrue(fixed.nextIndex() in 0..1)
			assertTrue(fixed.nextWeight() in 1..2)
		}
		
		val first = AtomicInteger(1)
		val second = AtomicInteger(1)
		val dynamic = WeightRandomizer.Dynamic(
			listOf(
				Supplier { first.get() },
				Supplier { second.get() },
			),
		)
		assertEquals(2, dynamic.size)
		
		repeat(50) {
			assertTrue(dynamic.nextIndex() in 0..1)
		}
		
		second.set(3)
		dynamic.update()
		assertTrue(dynamic.nextWeight() in 1..3)
		
		first.set(-1)
		assertFailsWith<IllegalArgumentException> {
			dynamic.update()
		}
	}
	
	@Test
	fun testWeightRandomizerInvalidDynamicInputs() {
		assertFailsWith<IllegalArgumentException> {
			WeightRandomizer.Dynamic(emptyList())
		}
		
		assertFailsWith<IllegalArgumentException> {
			WeightRandomizer.Dynamic(listOf(Supplier { 0 }))
		}
	}

	@Test
	fun testWeightRandomizerFixedInvalid() {
		assertFailsWith<IllegalArgumentException> {
			WeightRandomizer.Fixed(intArrayOf())
		}
		assertFailsWith<IllegalArgumentException> {
			WeightRandomizer.Fixed(listOf())
		}
		assertFailsWith<IllegalArgumentException> {
			WeightRandomizer.Fixed(intArrayOf(1, -1))
		}
		assertFailsWith<IllegalArgumentException> {
			WeightRandomizer.Fixed(intArrayOf(0, 0))
		}
	}
}
