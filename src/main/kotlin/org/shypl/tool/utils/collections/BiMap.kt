package org.shypl.tool.utils.collections

import java.io.Serializable
import java.util.function.BiFunction

interface BiMap<K, V> : Map<K, V> {
	fun getByValue(value: V): K?
}

interface MutableBiMap<K, V> : BiMap<K, V>, MutableMap<K, V>

fun <K, V> Map<K, V>.toBiMap(): BiMap<K, V> {
	return toMutableBiMap()
}

fun <K, V> Map<K, V>.toMutableBiMap(): MutableBiMap<K, V> {
	return HashBiMap<K, V>(this.size).also {
		it.putAll(this)
	}
}

fun <K, V> biMapOf(vararg pairs: Pair<K, V>) : BiMap<K, V> {
	return mutableBiMapOf(*pairs)
}

fun <K, V> mutableBiMapOf(vararg pairs: Pair<K, V>) : MutableBiMap<K, V> {
	return HashBiMap<K, V>(pairs.size).also {
		it.putAll(pairs)
	}
}


class HashBiMap<K, V>(initialCapacity: Int) : AbstractMutableMap<K, V>(), MutableBiMap<K, V>, Serializable {
	private val direct = HashMap<K, V>(initialCapacity)
	private val reverse = HashMap<V, K>(initialCapacity)
	
	override val size: Int
		get() = direct.size
	
	override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
		get() = EntrySet()
	
	override val keys: MutableSet<K>
		get() = KeySet()
	
	override val values: MutableCollection<V>
		get() = ValueSet()
	
	override fun get(key: K): V? {
		return direct[key]
	}
	
	override fun getByValue(value: V): K? {
		return reverse[value]
	}
	
	override fun containsKey(key: K): Boolean {
		return direct.containsKey(key)
	}
	
	override fun containsValue(value: V): Boolean {
		return reverse.containsKey(value)
	}
	
	override fun clear() {
		direct.clear()
		reverse.clear()
	}
	
	override fun put(key: K, value: V): V? {
		val oldValueOwnerExists = reverse.containsKey(value)
		val oldKey = reverse.remove(value)
		if (oldValueOwnerExists && oldKey != key) {
			@Suppress("UNCHECKED_CAST")
			direct.remove(oldKey as K)
		}
		val keyExists = direct.containsKey(key)
		val oldValue = direct.put(key, value)
		if (keyExists) {
			reverse.remove(oldValue)
		}
		reverse[value] = key
		return oldValue
	}
	
	override fun remove(key: K): V? {
		if (!direct.containsKey(key)) return null
		val value = direct.remove(key)
		reverse.remove(value)
		return value
	}
	
	/**
	 * Replaces all values atomically: if the new values are not unique, or [function] throws, the map stays unchanged.
	 *
	 * @throws IllegalArgumentException if [function] produces the same value for different keys
	 */
	override fun replaceAll(function: BiFunction<in K, in V, out V>) {
		val newReverse = HashMap<V, K>(direct.size)
		val newValues = ArrayList<V>(direct.size)
		for ((key, value) in direct) {
			val newValue = function.apply(key, value)
			require(!newReverse.containsKey(newValue)) { "Value already present: $newValue" }
			newReverse[newValue] = key
			newValues.add(newValue)
		}
		val iterator = newValues.iterator()
		for (entry in direct.entries) {
			entry.setValue(iterator.next())
		}
		reverse.clear()
		reverse.putAll(newReverse)
	}
	
	public override fun clone(): Any {
		return toMutableBiMap()
	}
	
	private inner class EntrySet : AbstractMutableSet<MutableMap.MutableEntry<K, V>>() {
		override val size: Int
			get() = direct.size
		
		override fun add(element: MutableMap.MutableEntry<K, V>): Boolean {
			throw UnsupportedOperationException()
		}
		
		override fun clear() {
			this@HashBiMap.clear()
		}
		
		override fun contains(element: MutableMap.MutableEntry<K, V>): Boolean {
			val key = element.key
			return direct.containsKey(key) && direct[key] == element.value
		}
		
		override fun remove(element: MutableMap.MutableEntry<K, V>): Boolean {
			if (!contains(element)) return false
			this@HashBiMap.remove(element.key)
			return true
		}
		
		override fun iterator(): MutableIterator<MutableMap.MutableEntry<K, V>> {
			return ViewIterator { Entry(it) }
		}
	}
	
	private inner class KeySet : AbstractMutableSet<K>() {
		override val size: Int
			get() = direct.size
		
		override fun add(element: K): Boolean {
			throw UnsupportedOperationException()
		}
		
		override fun clear() {
			this@HashBiMap.clear()
		}
		
		override fun contains(element: K): Boolean {
			return direct.containsKey(element)
		}
		
		override fun remove(element: K): Boolean {
			if (!direct.containsKey(element)) return false
			reverse.remove(direct.remove(element))
			return true
		}
		
		override fun iterator(): MutableIterator<K> {
			return ViewIterator { it.key }
		}
	}
	
	private inner class ValueSet : AbstractMutableSet<V>() {
		override val size: Int
			get() = direct.size
		
		override fun add(element: V): Boolean {
			throw UnsupportedOperationException()
		}
		
		override fun clear() {
			this@HashBiMap.clear()
		}
		
		override fun contains(element: V): Boolean {
			return reverse.containsKey(element)
		}
		
		override fun remove(element: V): Boolean {
			if (!reverse.containsKey(element)) return false
			@Suppress("UNCHECKED_CAST")
			direct.remove(reverse.remove(element) as K)
			return true
		}
		
		override fun iterator(): MutableIterator<V> {
			return ViewIterator { it.value }
		}
	}
	
	private inner class ViewIterator<T>(private val extract: (MutableMap.MutableEntry<K, V>) -> T) : MutableIterator<T> {
		private val iterator = direct.entries.iterator()
		private var last: MutableMap.MutableEntry<K, V>? = null
		
		override fun hasNext(): Boolean {
			return iterator.hasNext()
		}
		
		override fun next(): T {
			val entry = iterator.next()
			last = entry
			return extract(entry)
		}
		
		override fun remove() {
			val entry = checkNotNull(last) { "next() has not been called or remove() already called" }
			val value = entry.value
			iterator.remove()
			reverse.remove(value)
			last = null
		}
	}
	
	private inner class Entry(private val entry: MutableMap.MutableEntry<K, V>) : MutableMap.MutableEntry<K, V> {
		override val key: K
			get() = entry.key
		
		override val value: V
			get() = entry.value
		
		override fun setValue(newValue: V): V {
			// Write through the key: the underlying node may already be detached from the map
			val key = entry.key
			check(direct.containsKey(key)) { "Entry is no longer in the map: $key" }
			@Suppress("UNCHECKED_CAST")
			val oldValue = direct[key] as V
			if (oldValue == newValue) return oldValue
			require(!reverse.containsKey(newValue)) { "Value already present: $newValue" }
			direct[key] = newValue
			reverse.remove(oldValue)
			reverse[newValue] = key
			return oldValue
		}
		
		override fun equals(other: Any?): Boolean {
			return other is Map.Entry<*, *> && other.key == key && other.value == value
		}
		
		override fun hashCode(): Int {
			return key.hashCode() xor value.hashCode()
		}
		
		override fun toString(): String {
			return "$key=$value"
		}
	}
	
	private companion object {
		private const val serialVersionUID = 1L
	}
}
