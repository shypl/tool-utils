package org.shypl.tool.utils.event

import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.catching
import kotlin.reflect.KClass

/**
 * Observers registry of an event channel.
 *
 * Not thread-safe: the channel calls it strictly sequentially and never during [deliver],
 * so the observer collections are not modified while being iterated.
 *
 * With [manyObserversPerType] observers of a type are kept in a [LinkedHashSet] (removal in O(1)),
 * otherwise in an [ArrayList] (removal in O(n), less memory and faster iteration).
 */
internal class EventObservers<E : Any>(
	private val name: String,
	private val emerger: EventEmerger<E>,
	private val errorHandler: ErrorHandler,
	private val manyObserversPerType: Boolean,
) {
	private val map = HashMap<KClass<*>, MutableCollection<Observer>>()
	
	// The only observed type is the class of the event: delivered without building a list of types
	private val shallow = emerger is EventEmerger.Shallow
	
	fun add(observer: Observer) {
		if (observer.fn != null) {
			map.getOrPut(observer.type) { if (manyObserversPerType) LinkedHashSet() else ArrayList() }.add(observer)
		}
	}
	
	fun remove(observer: Observer) {
		observer.fn = null
		val observers = map[observer.type] ?: return
		if (observers.remove(observer) && observers.isEmpty()) {
			map.remove(observer.type)
		}
	}
	
	fun clear() {
		map.values.forEach { observers -> observers.forEach { it.fn = null } }
		map.clear()
	}
	
	/**
	 * Errors of the emerger and of the observers are reported to the error handler.
	 */
	fun deliver(event: E) {
		if (shallow) {
			deliver(event, event::class)
			return
		}
		var types = emptyList<KClass<out E>>()
		errorHandler.catching({ "$name failed to emerge types of ${event.javaClass.name}" }) {
			types = emerger.emerge(event::class)
		}
		for (type in types) {
			deliver(event, type)
		}
	}
	
	private fun deliver(event: E, type: KClass<*>) {
		map[type]?.forEach {
			val fn = it.fn ?: return@forEach
			errorHandler.catching({ "$name observer uncaught error on ${event.javaClass.name}" }) {
				fn(event)
			}
		}
	}
	
	/**
	 * The [fn] is released when the observer is removed, so a held canceled observer does not retain it.
	 */
	open class Observer(val type: KClass<*>, var fn: ((Any) -> Unit)?)
}
