package org.shypl.tool.utils.event

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.Assistant
import org.shypl.tool.utils.worker.Worker
import kotlin.reflect.KClass

/**
 * Thread-safe [EventChannel].
 *
 * All calls (observe, cancel, dispatch, clear) are performed strictly in call order as tasks of an internal [Worker]:
 * observe, cancel and clear as [Worker.execute] (inside the call if the worker is not working), events are always
 * delivered by the assistant ([Worker.defer]). A call made by an observer is performed after the current delivery.
 *
 * Errors of observers are reported to the error handler.
 *
 * @param manyObserversPerType optimizes canceling when many observers of the same type are expected (`false` by default).
 */
class WorkerEventChannel<E : Any>(
	assistant: Assistant,
	emerger: EventEmerger<E>,
	errorHandler: ErrorHandler,
	manyObserversPerType: Boolean,
) : ClearableEventChannel<E> {
	
	constructor(assistant: Assistant, emerger: EventEmerger<E>, errorHandler: ErrorHandler) : this(assistant, emerger, errorHandler, false)
	
	private val worker = Worker(assistant, errorHandler)
	private val observers = EventObservers("WorkerEventChannel", emerger, errorHandler, manyObserversPerType)
	
	override fun <T : E> observeEvent(type: KClass<T>, fn: (T) -> Unit): Cancelable {
		val observer = Observer(type, fn)
		worker.execute { observers.add(observer) }
		return observer
	}
	
	override fun dispatchEvent(event: E) {
		worker.defer { observers.deliver(event) }
	}
	
	override fun clear() {
		worker.execute { observers.clear() }
	}
	
	@Suppress("UNCHECKED_CAST")
	private inner class Observer<T : Any>(type: KClass<T>, fn: (T) -> Unit) : EventObservers.Observer(type, fn as (Any) -> Unit), Cancelable {
		override fun cancel() {
			worker.execute { observers.remove(this) }
		}
	}
}
