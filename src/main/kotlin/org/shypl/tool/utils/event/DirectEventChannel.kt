package org.shypl.tool.utils.event

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import kotlin.reflect.KClass

/**
 * Not thread-safe [EventChannel], intended for single-threaded use (typically inside a [org.shypl.tool.utils.worker.Worker]).
 *
 * All calls (observe, cancel, dispatch, clear) are performed strictly in call order. A call made while another one
 * is being performed (e.g. by an observer during an event delivery) is queued and performed after it,
 * so an observer added or canceled during a delivery is not affected by it.
 *
 * Errors of observers are reported to the error handler. A fatal error is rethrown and discards the queued calls.
 *
 * @param manyObserversPerType optimizes canceling when many observers of the same type are expected (`false` by default).
 */
class DirectEventChannel<E : Any>(
	emerger: EventEmerger<E>,
	errorHandler: ErrorHandler,
	manyObserversPerType: Boolean,
) : ClearableEventChannel<E> {
	
	constructor(emerger: EventEmerger<E>, errorHandler: ErrorHandler) : this(emerger, errorHandler, false)
	
	private val observers = EventObservers("DirectEventChannel", emerger, errorHandler, manyObserversPerType)
	private val queue = ArrayDeque<() -> Unit>()
	private var busy = false
	
	override fun <T : E> observeEvent(type: KClass<T>, fn: (T) -> Unit): Cancelable {
		val observer = Observer(type, fn)
		perform { observers.add(observer) }
		return observer
	}
	
	override fun dispatchEvent(event: E) {
		perform { observers.deliver(event) }
	}
	
	override fun clear() {
		perform { observers.clear() }
	}
	
	private fun perform(action: () -> Unit) {
		if (busy) {
			queue.addLast(action)
			return
		}
		busy = true
		try {
			var next: (() -> Unit)? = action
			while (next != null) {
				next()
				next = queue.removeFirstOrNull()
			}
		}
		finally {
			queue.clear()
			busy = false
		}
	}
	
	@Suppress("UNCHECKED_CAST")
	private inner class Observer<T : Any>(type: KClass<T>, fn: (T) -> Unit) : EventObservers.Observer(type, fn as (Any) -> Unit), Cancelable {
		override fun cancel() {
			perform { observers.remove(this) }
		}
	}
}