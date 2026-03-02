package org.shypl.tool.utils.math

import java.util.function.Supplier
import kotlin.random.Random

abstract class WeightRandomizer {
	protected abstract val totalWeight: Int

	abstract val size: Int
	
	abstract fun getWeight(index: Int): Int
	
	fun nextIndex(): Int {
		val r = Random.nextInt(totalWeight)
		var a = 0
		var i = 0
		
		while (true) {
			a += getWeight(i)
			if (a > r) {
				return i
			}
			++i
		}
	}
	
	fun nextWeight(): Int {
		return getWeight(nextIndex())
	}
	
	class Fixed(weights: IntArray) : WeightRandomizer() {
		private val weights = weights.copyOf()
		
		constructor(weights: List<Int>) : this(weights.toIntArray())
		
		override val size: Int
			get() = weights.size

		override val totalWeight = weights.sum()
		
		init {
			require(weights.isNotEmpty()) { "Weights list must not be empty" }
			weights.forEachIndexed { i, weight ->
				require(weight >= 0) { "Weight must be non-negative (index: $i, value: $weight)" }
			}
			require(totalWeight > 0) { "Total weight must be greater than zero: $totalWeight" }
		}
		
		override fun getWeight(index: Int) = weights[index]
	}
	
	class Dynamic(private val weights: List<Supplier<Int>>) : WeightRandomizer() {
		
		override var totalWeight: Int = 0
		
		override val size: Int
			get() = weights.size

		init {
			require(weights.isNotEmpty()) { "Weights list must not be empty" }
			update()
		}
		
		fun update() {
			totalWeight = weights.foldIndexed(0) { i, sum, supplier ->
				val weight = supplier.get()
				require(weight >= 0) { "Weight must be non-negative (index: $i, value: $weight)" }
				sum + weight
			}
			require(totalWeight > 0) { "Total weight must be greater than zero: $totalWeight" }
		}
		
		override fun getWeight(index: Int) = weights[index].get()
	}
}
