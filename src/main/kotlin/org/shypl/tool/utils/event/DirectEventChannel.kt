package org.shypl.tool.utils.event

import org.shypl.tool.lang.EMPTY_FUNCTION_1
import org.shypl.tool.lang.clearAndEach
import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.protect
import java.util.*
import kotlin.reflect.KClass

/**
 * Not thread-safe EventChannel
 */
class DirectEventChannel<E : Any>(
	private val emerger: EventEmerger<E>,
	private val errorHandler: ErrorHandler
) : ClearableEventChannel<E> {
	
	private val observersMap = HashMap<KClass<out E>, Observers>()
	private var deferredQueue: ArrayList<Deferred>? = null
	@Volatile private var dispatching = false
	
	override fun <T : E> observeEvent(type: KClass<T>, fn: (T) -> Unit): Cancelable {
		return observersMap.getOrPut(type, this::Observers).add(fn)
	}
	
	override fun dispatchEvent(event: E) {
		if (dispatching) {
			defer(Deferred.Dispatch(this, event))
		}
		else {
			dispatching = true
			emerger.emerge(event::class).forEach {
				observersMap[it]?.dispatch(event)
			}
			dispatching = false
			
			processDeferred()
		}
	}
	
	override fun clear() {
		if (dispatching) {
			defer(Deferred.Clear(this))
		}
		else {
			observersMap.values.forEach { it.clear() }
		}
	}
	
	private fun defer(deferred: Deferred) {
		var queue = deferredQueue
		if (queue == null) {
			queue = ArrayList()
			deferredQueue = queue
		}
		queue.add(deferred)
	}
	
	private fun processDeferred() {
		val queue = deferredQueue
		if (!queue.isNullOrEmpty()) {
			queue.clearAndEach(Deferred::execute)
		}
		
	}
	
	private sealed interface Deferred {
		
		fun execute()
		
		class Dispatch<E : Any>(private val channel: DirectEventChannel<E>, private val event: E) : Deferred {
			override fun execute() = channel.dispatchEvent(event)
		}
		
		class Cancel(private val observer: DirectEventChannel<out Any>.Observer) : Deferred {
			override fun execute() = observer.cancel()
		}
		
		class Clear(private val channel: DirectEventChannel<*>) : Deferred {
			override fun execute() = channel.clear()
		}
	}
	
	private inner class Observers {
		private val observers = ArrayList<Observer>()
		
		fun <T : Any> add(receiver: (T) -> Unit): Cancelable {
			@Suppress("UNCHECKED_CAST")
			val r = Observer(receiver as (Any) -> Unit, observers)
			observers.add(r)
			return r
		}
		
		fun dispatch(event: Any) {
			observers.forEach {
				errorHandler.protect("DirectEventChannel run code uncaught error") {
					it.receive(event)
				}
			}
		}
		
		fun clear() {
			observers.clearAndEach { it.cancel() }
		}
	}
	
	private inner class Observer(
		@Volatile private var fn: (Any) -> Unit,
		@Volatile private var observers: MutableCollection<Observer>,
	) : Cancelable {
		override fun cancel() {
			if (dispatching) {
				defer(Deferred.Cancel(this))
			}
			else {
				observers.remove(this)
				observers = Collections.emptyList()
				fn = EMPTY_FUNCTION_1
			}
		}
		
		fun receive(event: Any) {
			fn(event)
		}
	}
}