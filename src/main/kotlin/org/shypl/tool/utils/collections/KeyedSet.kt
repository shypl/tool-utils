package org.shypl.tool.utils.collections

import java.util.*

/**
 * Set of elements identified by a key extracted from each element.
 *
 * Membership (`contains`, `containsAll`, and `remove` / `retainAll` in [MutableKeyedSet]) is determined by the key only.
 * `equals` / `hashCode` compare elements, as required by the [Set] contract.
 */
interface KeyedSet<K : Any, out E : Any> : Set<E> {
	val keys: Set<K>
	
	operator fun get(key: K): E?
	
	fun containsKey(key: K): Boolean
}

interface MutableKeyedSet<K : Any, E : Any> : MutableCollection<E>, KeyedSet<K, E> {
	/**
	 * Returns the key of [element], as it would be stored by [add].
	 */
	fun keyOf(element: E): K
	
	/**
	 * Adds [element], replacing an existing element with the same key.
	 *
	 * @return `true` if the set has changed: the key was absent or the replaced element is not equal to [element]
	 */
	override fun add(element: E): Boolean
	
	fun removeKey(key: K): E?
}


/**
 * Returns the element of [key], or adds the one produced by [element].
 *
 * @throws IllegalArgumentException if the produced element has another key; the set stays unchanged
 */
inline fun <K : Any, E : Any> MutableKeyedSet<K, E>.getOrAdd(key: K, element: (K) -> E): E {
	var e = get(key)
	if (e == null) {
		e = element(key)
		val k = keyOf(e)
		require(k == key) { "Element $e has key $k instead of $key" }
		add(e)
	}
	return e
}

/** If several elements have the same key, the last one is kept. */
fun <K : Any, E : Any> Collection<E>.toKeySet(keyer: (E) -> K): KeyedSet<K, E> {
	return MapKeyedSet.trusted(keyer, HashMap<K, E>(size).addElements(keyer, this))
}

/** If several elements have the same key, the last one is kept. */
fun <K : Any, E : Any> Collection<E>.toMutableKeySet(keyer: (E) -> K): MutableKeyedSet<K, E> {
	return MapMutableKeyedSet.trusted(keyer, HashMap<K, E>(size).addElements(keyer, this))
}

/** If several elements have the same key, the last one is kept. */
fun <K : Any, E : Any> Iterable<E>.toKeySet(keyer: (E) -> K): KeyedSet<K, E> {
	return MapKeyedSet.trusted(keyer, HashMap<K, E>().addElements(keyer, this))
}

/** If several elements have the same key, the last one is kept. */
fun <K : Any, E : Any> Iterable<E>.toMutableKeySet(keyer: (E) -> K): MutableKeyedSet<K, E> {
	return MapMutableKeyedSet.trusted(keyer, HashMap<K, E>().addElements(keyer, this))
}

/** If several elements have the same key, the last one is kept. */
fun <K : Any, E : Any> Array<E>.toKeySet(keyer: (E) -> K): KeyedSet<K, E> {
	return MapKeyedSet.trusted(keyer, HashMap<K, E>(size).addElements(keyer, this))
}

/** If several elements have the same key, the last one is kept. */
fun <K : Any, E : Any> Array<E>.toMutableKeySet(keyer: (E) -> K): MutableKeyedSet<K, E> {
	return MapMutableKeyedSet.trusted(keyer, HashMap<K, E>(size).addElements(keyer, this))
}


fun <K : Any, E : Any> emptyKeyedSet(): KeyedSet<K, E> {
	@Suppress("UNCHECKED_CAST")
	return EmptyKeyedSet as KeyedSet<K, E>
}

fun <K : Any, E : Any> keyedSetOf(@Suppress("UNUSED_PARAMETER") keyer: (E) -> K): KeyedSet<K, E> {
	return emptyKeyedSet()
}

/** If several elements have the same key, the last one is kept. */
fun <K : Any, E : Any> keyedSetOf(keyer: (E) -> K, vararg elements: E): KeyedSet<K, E> {
	return MapKeyedSet.trusted(keyer, elementsToHashMap(keyer, elements))
}

fun <K : Any, E : Any> mutableKeyedSetOf(keyer: (E) -> K): MutableKeyedSet<K, E> {
	return MapMutableKeyedSet.trusted(keyer, HashMap())
}

/** If several elements have the same key, the last one is kept. */
fun <K : Any, E : Any> mutableKeyedSetOf(keyer: (E) -> K, vararg elements: E): MutableKeyedSet<K, E> {
	return MapMutableKeyedSet.trusted(keyer, elementsToHashMap(keyer, elements))
}

private fun <K : Any, E : Any> elementsToHashMap(keyer: (E) -> K, elements: Array<out E>): HashMap<K, E> {
	return HashMap<K, E>(elements.size).also { m -> elements.forEach { m[keyer(it)] = it } }
}

private fun <K : Any, E : Any> MutableMap<K, E>.addElements(keyer: (E) -> K, elements: Iterable<E>): MutableMap<K, E> {
	elements.forEach { set(keyer(it), it) }
	return this
}


/** If several mapped elements have the same key, the last one is kept. */
fun <K : Any, E : Any, R : Any> Collection<E>.mapKeySet(keyer: (R) -> K, mapper: (E) -> R): KeyedSet<K, R> {
	return MapKeyedSet.trusted(keyer, HashMap<K, R>(size).addElements(keyer, map(mapper)))
}

/** If several mapped elements have the same key, the last one is kept. */
fun <K : Any, E : Any, R : Any> Collection<E>.mapMutableKeySet(keyer: (R) -> K, mapper: (E) -> R): MutableKeyedSet<K, R> {
	return MapMutableKeyedSet.trusted(keyer, HashMap<K, R>(size).addElements(keyer, map(mapper)))
}


/** If several mapped elements have the same key, the last one is kept. */
fun <K : Any, E : Any, R : Any> Iterable<E>.mapKeySet(keyer: (R) -> K, mapper: (E) -> R): KeyedSet<K, R> {
	return MapKeyedSet.trusted(keyer, HashMap<K, R>().addElements(keyer, map(mapper)))
}

/** If several mapped elements have the same key, the last one is kept. */
fun <K : Any, E : Any, R : Any> Iterable<E>.mapMutableKeySet(keyer: (R) -> K, mapper: (E) -> R): MutableKeyedSet<K, R> {
	return MapMutableKeyedSet.trusted(keyer, HashMap<K, R>().addElements(keyer, map(mapper)))
}


/** If several mapped elements have the same key, the last one is kept. */
fun <K : Any, E : Any, R : Any> Array<E>.mapKeySet(keyer: (R) -> K, mapper: (E) -> R): KeyedSet<K, R> {
	return MapKeyedSet.trusted(keyer, HashMap<K, R>(size).addElements(keyer, map(mapper)))
}

/** If several mapped elements have the same key, the last one is kept. */
fun <K : Any, E : Any, R : Any> Array<E>.mapMutableKeySet(keyer: (R) -> K, mapper: (E) -> R): MutableKeyedSet<K, R> {
	return MapMutableKeyedSet.trusted(keyer, HashMap<K, R>(size).addElements(keyer, map(mapper)))
}


private fun <K : Any, E : Any> MutableMap<K, E>.addElements(keyer: (E) -> K, elements: Array<E>): MutableMap<K, E> {
	elements.forEach { set(keyer(it), it) }
	return this
}

private fun <K : Any, E : Any, M : Map<K, E>> M.checkKeys(keyer: (E) -> K): M {
	forEach { (key, element) ->
		require(keyer(element) == key) { "Key $key does not match the key of element $element" }
	}
	return this
}

private object EmptyKeyedSet : KeyedSet<Any, Any> {
	override val size: Int get() = 0
	override val keys: Set<Any> get() = emptySet()
	override fun isEmpty(): Boolean = true
	override fun get(key: Any): Any? = null
	override fun containsKey(key: Any): Boolean = false
	override fun contains(element: Any): Boolean = false
	override fun containsAll(elements: Collection<Any>): Boolean = elements.isEmpty()
	override fun iterator(): Iterator<Any> = emptyList<Any>().iterator()
	override fun equals(other: Any?): Boolean = other is Set<*> && other.isEmpty()
	override fun hashCode(): Int = 0
	override fun toString(): String = "[]"
}


abstract class AbstractKeyedSet<K : Any, E : Any>(protected val keyer: (E) -> K) : KeyedSet<K, E> {
	override fun contains(element: E): Boolean {
		return containsKey(keyer(element))
	}
	
	override fun containsAll(elements: Collection<E>): Boolean {
		return elements.all { contains(it) }
	}
	
	override fun equals(other: Any?): Boolean {
		if (other === this) return true
		if (other !is Set<*> || other.size != size) return false
		// Compare elements, not keys, to stay consistent with hashCode
		return if (other is KeyedSet<*, *>) other.toHashSet().containsAll(this) else other.containsAll(this)
	}
	
	override fun hashCode(): Int {
		return sumOf { it.hashCode() }
	}
	
	override fun toString(): String {
		return joinToString(", ", "[", "]")
	}
}

abstract class AbstractMapKeyedSet<K : Any, E : Any, M : Map<K, E>>(keyer: (E) -> K, protected val map: M) : AbstractKeyedSet<K, E>(keyer) {
	override val size: Int
		get() = map.size
	
	override val keys: Set<K>
		get() = map.keys
	
	override fun containsKey(key: K): Boolean {
		return map.containsKey(key)
	}
	
	override fun isEmpty(): Boolean {
		return map.isEmpty()
	}
	
	override fun iterator(): Iterator<E> {
		return map.values.iterator()
	}
	
	override fun get(key: K): E? {
		return map[key]
	}
}


// The private constructor has swapped parameters to differ from the public validating one
open class MapKeyedSet<K : Any, E : Any> private constructor(
	map: Map<K, E>,
	keyer: (E) -> K,
) : AbstractMapKeyedSet<K, E, Map<K, E>>(keyer, map) {
	
	/**
	 * Creates a set backed by [map], not a copy of it: [map] must not be modified afterward.
	 *
	 * @throws IllegalArgumentException if some key of [map] does not match the [keyer] result for its element
	 */
	constructor(keyer: (E) -> K, map: Map<K, E>) : this(map.checkKeys(keyer), keyer)
	
	internal companion object {
		/** Skips key validation, for maps built by this file's factories. */
		@JvmSynthetic
		fun <K : Any, E : Any> trusted(keyer: (E) -> K, map: Map<K, E>): MapKeyedSet<K, E> = MapKeyedSet(map, keyer)
	}
	
	override val keys: Set<K> = Collections.unmodifiableSet(map.keys)
	
	private val elements: Collection<E> = Collections.unmodifiableCollection(map.values)
	
	override fun iterator(): Iterator<E> {
		return elements.iterator()
	}
}

// The private constructor has swapped parameters to differ from the public validating one
open class MapMutableKeyedSet<K : Any, E : Any> private constructor(
	map: MutableMap<K, E>,
	keyer: (E) -> K,
) : AbstractMapKeyedSet<K, E, MutableMap<K, E>>(keyer, map), MutableKeyedSet<K, E> {
	
	/**
	 * Creates a set backed by [map], not a copy of it: changes made through the set are written to [map],
	 * and [map] must not be modified directly afterward.
	 *
	 * @throws IllegalArgumentException if some key of [map] does not match the [keyer] result for its element
	 */
	constructor(keyer: (E) -> K, map: MutableMap<K, E>) : this(map.checkKeys(keyer), keyer)
	
	internal companion object {
		/** Skips key validation, for maps built by this file's factories. */
		@JvmSynthetic
		fun <K : Any, E : Any> trusted(keyer: (E) -> K, map: MutableMap<K, E>): MapMutableKeyedSet<K, E> = MapMutableKeyedSet(map, keyer)
	}
	
	override fun keyOf(element: E): K {
		return keyer(element)
	}
	
	override fun removeKey(key: K): E? {
		return map.remove(key)
	}
	
	override fun addAll(elements: Collection<E>): Boolean {
		return elements.fold(false) { m, e -> add(e) || m }
	}
	
	override fun clear() {
		map.clear()
	}
	
	override fun iterator(): MutableIterator<E> {
		return map.values.iterator()
	}
	
	override fun removeAll(elements: Collection<E>): Boolean {
		return elements.fold(false) { m, e -> remove(e) || m }
	}
	
	override fun retainAll(elements: Collection<E>): Boolean {
		return map.keys.retainAll(elements.mapTo(HashSet(elements.size)) { keyer(it) })
	}
	
	override fun add(element: E): Boolean {
		return map.put(keyer(element), element) != element
	}
	
	override fun remove(element: E): Boolean {
		return map.remove(keyer(element)) != null
	}
}
