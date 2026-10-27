package org.shypl.tool.utils.pool

import org.shypl.tool.utils.ErrorHandler
import java.util.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * Pool that keeps up to [capacity] idle instances in a lock-free, allocation-free bounded ring (Vyukov MPMC queue).
 * Zero capacity disables pooling: every [take] produces a new instance, every [back] disposes it.
 *
 * With [tracking] enabled (debugging and tests) the pool remembers every taken instance with the stack trace of its [take]:
 * [back] and [discard] of an instance that is not taken from this pool or already returned fail with [IllegalStateException]
 * and leave the instance untouched, [outstanding] and [outstandingTraces] reveal leaks.
 * Disabled tracking costs nothing.
 */
open class ArrayObjectPool<T : Any>(
	private val capacity: Int,
	allocator: ObjectAllocator<T>,
	tracking: Boolean = false,
) : AbstractObjectPool<T>(allocator) {
	
	init {
		require(capacity >= 0) { "Capacity must not be negative: $capacity" }
	}
	
	private val buffer = AtomicReferenceArray<T?>(capacity)
	private val sequences = AtomicLongArray(capacity).also { for (i in 0 until capacity) it.set(i, i.toLong()) }
	private val enqueuePosition = AtomicLong()
	private val dequeuePosition = AtomicLong()
	
	// Stored instances plus slots reserved by `back` calls in progress; never exceeds capacity
	private val size = AtomicInteger()
	
	@Volatile
	private var closed = false
	
	// Taken instances with the stack traces of their `take`; null if tracking is disabled
	private val taken: IdentityHashMap<T, Throwable>? = if (tracking) IdentityHashMap() else null
	
	/**
	 * Number of taken instances that are not returned yet.
	 * @throws IllegalStateException if tracking is disabled
	 */
	val outstanding: Int
		get() = trackedInstances().let { synchronized(it) { it.size } }
	
	/**
	 * Stack traces of [take] calls whose instances are not returned yet.
	 * @throws IllegalStateException if tracking is disabled
	 */
	fun outstandingTraces(): List<Throwable> {
		return trackedInstances().let { synchronized(it) { it.values.toList() } }
	}
	
	override fun take(): T {
		check(!closed) { "Pool is closed" }
		val instance = poll() ?: produceInstance()
		if (taken != null) {
			track(taken, instance)
		}
		return instance
	}
	
	override fun back(instance: T) {
		if (taken != null) {
			untrack(taken, instance)
		}
		
		if (closed || !reserve()) {
			disposeInstance(instance)
			return
		}
		
		try {
			clearInstance(instance)
		}
		catch (e: Throwable) {
			size.decrementAndGet()
			ErrorHandler.rethrowAfter(e) { disposeInstance(instance) }
		}
		
		if (!offer(instance)) {
			// The ring slot is still being released by a concurrent take
			size.decrementAndGet()
			disposeInstance(instance)
			return
		}
		
		// close() may have drained the ring before the offer
		if (closed) {
			clear()
		}
	}
	
	override fun clear() {
		var error: Throwable? = null
		while (true) {
			val instance = poll() ?: break
			try {
				disposeInstance(instance)
			}
			catch (e: Throwable) {
				if (error == null) error = e else error.addSuppressed(e)
			}
		}
		if (error != null) {
			throw error
		}
	}
	
	override fun discard(instance: T) {
		if (taken != null) {
			untrack(taken, instance)
		}
		super.discard(instance)
	}
	
	override fun close() {
		closed = true
		clear()
	}
	
	private fun trackedInstances(): IdentityHashMap<T, Throwable> {
		return checkNotNull(taken) { "Tracking is disabled" }
	}
	
	private fun track(taken: IdentityHashMap<T, Throwable>, instance: T) {
		val trace = Throwable("Instance taken by thread ${Thread.currentThread().name}")
		synchronized(taken) {
			taken.put(instance, trace)
		}
	}
	
	private fun untrack(taken: IdentityHashMap<T, Throwable>, instance: T) {
		synchronized(taken) {
			checkNotNull(taken.remove(instance)) { "Instance is not taken from this pool or already returned" }
		}
	}
	
	private fun reserve(): Boolean {
		while (true) {
			val s = size.get()
			if (s >= capacity) return false
			if (size.compareAndSet(s, s + 1)) return true
		}
	}
	
	private fun offer(instance: T): Boolean {
		var position = enqueuePosition.get()
		while (true) {
			val index = (position % capacity).toInt()
			val delta = sequences.get(index) - position
			if (delta == 0L) {
				if (enqueuePosition.compareAndSet(position, position + 1)) {
					buffer.set(index, instance)
					sequences.set(index, position + 1)
					return true
				}
				position = enqueuePosition.get()
			}
			else if (delta < 0) {
				return false
			}
			else {
				position = enqueuePosition.get()
			}
		}
	}
	
	private fun poll(): T? {
		if (capacity == 0) return null
		
		var position = dequeuePosition.get()
		while (true) {
			val index = (position % capacity).toInt()
			val delta = sequences.get(index) - (position + 1)
			if (delta == 0L) {
				if (dequeuePosition.compareAndSet(position, position + 1)) {
					val instance = buffer.get(index)!!
					buffer.set(index, null)
					sequences.set(index, position + capacity)
					size.decrementAndGet()
					return instance
				}
				position = dequeuePosition.get()
			}
			else if (delta < 0) {
				return null
			}
			else {
				position = dequeuePosition.get()
			}
		}
	}
}
