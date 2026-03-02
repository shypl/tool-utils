package org.shypl.tool.utils.event

import org.shypl.tool.lang.EMPTY_FUNCTION_1
import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.Assistant
import org.shypl.tool.utils.worker.Worker
import org.shypl.tool.utils.protect
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.reflect.KClass

/**
 * Thread-safe EventChannel
 */
class WorkerEventChannel<E : Any>(
	assistant: Assistant,
	private val emerger: EventEmerger<E>,
	private val errorHandler: ErrorHandler
) : ClearableEventChannel<E> {
	
	private val worker = Worker(assistant, errorHandler)
	private val observersMap = ConcurrentHashMap<KClass<out E>, Observers>()
	
	override fun <T : E> observeEvent(type: KClass<T>, fn: (T) -> Unit): Cancelable {
		return observersMap.getOrPut(type, this::Observers).add(fn)
	}
	
	override fun dispatchEvent(event: E) {
		worker.defer {
			emerger.emerge(event::class).forEach {
				observersMap[it]?.dispatch(event)
			}
		}
	}
	
	override fun clear() {
		worker.defer {
			observersMap.values.forEach { it.clear() }
		}
	}
	
	private inner class Observers {
		private val observers = CopyOnWriteArrayList<Observer>()
		
		fun <T : Any> add(receiver: (T) -> Unit): Cancelable {
			@Suppress("UNCHECKED_CAST")
			val r = Observer(receiver as (Any) -> Unit, observers)
			observers.add(r)
			return r
		}
		
		fun dispatch(event: Any) {
			observers.forEach {
				errorHandler.protect("WorkerEventChannel run code uncaught error") {
					it.receive(event)
				}
			}
		}
		
		fun clear() {
			observers.forEach { it.cancel() }
		}
	}
	
	private class Observer(
		@Volatile private var fn: (Any) -> Unit,
		@Volatile private var observers: MutableCollection<Observer>,
	) : Cancelable {
		override fun cancel() {
			if (observers.remove(this)) {
				fn = EMPTY_FUNCTION_1
				observers = Collections.emptySet()
			}
		}
		
		fun receive(event: Any) {
			fn.invoke(event)
		}
	}
}