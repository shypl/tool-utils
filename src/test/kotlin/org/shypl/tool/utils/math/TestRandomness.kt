package org.shypl.tool.utils.math

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class TestRandomness {
	@Test
	fun testGambleSpecialChances() {
		assertTrue(Randomness.gamble(1.0))
		assertTrue(!Randomness.gamble(0.0))
		
		var gotTrue = false
		var gotFalse = false
		repeat(100) {
			if (Randomness.gamble(0.5)) gotTrue = true else gotFalse = true
		}
		assertTrue(gotTrue && gotFalse)
		
		gotTrue = false
		gotFalse = false
		repeat(100) {
			if (Randomness.gamble(0.25)) gotTrue = true else gotFalse = true
		}
		assertTrue(gotTrue && gotFalse)
	}
	
	@Test
	fun testOfRangeWithMaxIntUpperBound() {
		repeat(1_000) {
			val value = Randomness.ofRange(Int.MAX_VALUE - 5, Int.MAX_VALUE)
			assertTrue(value in (Int.MAX_VALUE - 5)..Int.MAX_VALUE)
		}
	}
	
	@Test
	fun testOfRangeSinglePointAndRegularRange() {
		assertEquals(7, Randomness.ofRange(7, 7))
		val value = Randomness.ofRange(1, 2)
		assertTrue(value == 1 || value == 2)
		assertNotEquals(3, value)
	}
	
	@Test
	fun testOfRangeInvalidBounds() {
		assertFailsWith<IllegalArgumentException> {
			Randomness.ofRange(2, 1)
		}
	}
}
