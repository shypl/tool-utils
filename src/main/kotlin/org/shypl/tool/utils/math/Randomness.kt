package org.shypl.tool.utils.math

import kotlin.random.Random

object Randomness {
	fun gamble(chance: Double): Boolean {
		return when (chance) {
			0.0  -> false
			1.0  -> true
			0.5  -> Random.nextBoolean()
			else -> Random.nextDouble() < chance
		}
	}
	
	fun ofRange(from: Int, to: Int): Int {
		require(from <= to) { "from ($from) must be less than or equal to to ($to)" }
		if (from == to) return from
		return if (to == Int.MAX_VALUE) {
			Random.nextLong(from.toLong(), to.toLong() + 1L).toInt()
		}
		else {
			Random.nextInt(from, to + 1)
		}
	}
}
