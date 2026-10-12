package org.shypl.tool.utils.event

import java.util.*
import kotlin.reflect.KClass

interface EventEmerger<E : Any> {
	/**
	 * Returns the observed types that receive an event of the [type], each type before its supertypes.
	 * The result is immutable.
	 */
	fun emerge(type: KClass<*>): List<KClass<out E>>
	
	/**
	 * Only the exact class of the event. Event channels deliver by it directly, without calling [emerge].
	 */
	class Shallow<E : Any> : EventEmerger<E> {
		override fun emerge(type: KClass<*>): List<KClass<out E>> {
			@Suppress("UNCHECKED_CAST")
			return listOf(type as KClass<out E>)
		}
	}
	
	/**
	 * The class of the event and all its supertypes up to (and including) the root [type].
	 * Types that are not subtypes of the root have no observed types.
	 */
	class Deep<E : Any>(type: KClass<E>) : EventEmerger<E> {
		
		private val root = type.javaObjectType
		
		// ClassValue does not prevent unloading of the event classes
		private val cache = object : ClassValue<List<KClass<out E>>>() {
			override fun computeValue(type: Class<*>): List<KClass<out E>> = collect(type)
		}
		
		override fun emerge(type: KClass<*>): List<KClass<out E>> {
			return cache.get(type.javaObjectType)
		}
		
		private fun collect(type: Class<*>): List<KClass<out E>> {
			val found = LinkedHashSet<Class<*>>()
			collect(type, found)
			if (found.isEmpty()) return emptyList()
			
			// Each type goes after all its subtypes
			val rest = found.toMutableList()
			val result = ArrayList<KClass<out E>>(rest.size)
			while (rest.isNotEmpty()) {
				val next = rest.first { c -> rest.none { it !== c && c.isAssignableFrom(it) } }
				rest.remove(next)
				@Suppress("UNCHECKED_CAST")
				result.add(next.kotlin as KClass<out E>)
			}
			return Collections.unmodifiableList(result)
		}
		
		private fun collect(type: Class<*>, target: MutableSet<Class<*>>) {
			if (root.isAssignableFrom(type) && target.add(type)) {
				type.superclass?.let { collect(it, target) }
				type.interfaces.forEach { collect(it, target) }
			}
		}
	}
}
