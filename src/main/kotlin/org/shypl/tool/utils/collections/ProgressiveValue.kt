package org.shypl.tool.utils.collections

interface ProgressiveValue<P : Comparable<P>, V : Any> {
	val elements: List<Pair<P, V>>
	
	/**
	 * Returns the value of the greatest threshold not exceeding [progress],
	 * or the value of the first threshold if [progress] is below all of them.
	 */
	operator fun get(progress: P): V
	
	companion object {
		fun <K : Comparable<K>, V : Any> fromMap(map: Map<K, V>): ProgressiveValue<K, V> {
			return MapProgressiveValue(map)
		}
	}
}

class MapProgressiveValue<P : Comparable<P>, V : Any>(map: Map<P, V>) : ProgressiveValue<P, V> {
	
	override val elements = map.toList().sortedBy { it.first }
	
	init {
		require(elements.isNotEmpty()) { "ProgressiveValue elements must not be empty" }
	}
	
	override fun get(progress: P): V {
		val index = elements.binarySearchBy(progress) { it.first }
		return when {
			index >= 0  -> elements[index].second
			index == -1 -> elements.first().second
			else        -> elements[-index - 2].second
		}
	}
}