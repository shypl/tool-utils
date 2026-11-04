package org.shypl.tool.utils.operation

import org.shypl.tool.utils.Cancelable
import java.util.concurrent.atomic.AtomicReference

/**
 * Operation of a set of observers [F], in the order of adding; adding an observer that is already there returns
 * its existing [Cancelable]. [cancel] removes all observers, the depo stays usable.
 *
 * `invoke` calls the observers present at the call start and still present at the moment of their own call,
 * so an observer removed during the invocation is skipped and one added during it is not called.
 * `invokeAndCancel` detaches all observers at its start (the depo becomes empty right away, [onEmpty] is called
 * before the observers) and calls each of them at most once even if re-entered; observers added during it are
 * removed at its end. Every observer is reached even if some throw: the first error is rethrown after all of them,
 * the others are attached to it as suppressed.
 *
 * Optimized for invocation: observers are kept in a copy-on-write array, `invoke` takes no lock and allocates
 * nothing, while [add] and [remove] copy the array (O(n)) under the lock.
 *
 * [onFill] is called when the depo gets the first observer, [onEmpty] when it loses the last one. They are called
 * under the depo lock, so they strictly alternate even under concurrent changes; they must not wait for other
 * threads that use the depo. An error of a hook propagates to the caller of the change, the change itself stays
 * applied.
 *
 * Thread-safe; observers are called outside the lock, an `invoke` concurrent with a removal may still call
 * the removed observer. A removed observer is released, so a held [Cancelable] does not retain it.
 */
sealed class OperationDepo<F : Function<Unit>>(
	private val onFill: (() -> Unit)?,
	private val onEmpty: (() -> Unit)?,
) : Cancelable {

	// Never modified, only replaced under the lock
	@Volatile
	private var items: Array<Item> = EMPTY

	val size: Int
		get() = items.size

	fun isEmpty(): Boolean = items.isEmpty()

	fun isNotEmpty(): Boolean = items.isNotEmpty()

	operator fun contains(observer: F): Boolean = items.any { it.get() == observer }

	fun add(observer: F): Cancelable = synchronized(this) {
		val items = items
		for (item in items) {
			if (item.get() == observer) return item
		}
		val item = Item(this, observer)
		this.items = items + item
		if (items.isEmpty()) onFill?.invoke()
		item
	}

	fun remove(observer: F): Boolean = synchronized(this) {
		val items = items
		val index = items.indexOfFirst { it.get() == observer }
		if (index == -1) return false
		items[index].set(null)
		removeAt(items, index)
		true
	}

	fun clear() {
		synchronized(this) {
			val items = items
			if (items.isEmpty()) return
			this.items = EMPTY
			for (item in items) item.set(null)
			onEmpty?.invoke()
		}
	}

	override fun cancel() {
		clear()
	}

	internal inline fun invokeObservers(call: (F) -> Unit) {
		var error: Throwable? = null
		for (item in items) {
			@Suppress("UNCHECKED_CAST")
			val observer = item.get() as F? ?: continue
			try {
				call(observer)
			}
			catch (e: Throwable) {
				error = collectError(error, e)
			}
		}
		if (error != null) throw error
	}

	internal inline fun invokeAndCancelObservers(call: (F) -> Unit) {
		var error: Throwable? = null
		val items = synchronized(this) {
			val items = items
			if (items.isNotEmpty()) {
				this.items = EMPTY
				try {
					onEmpty?.invoke()
				}
				catch (e: Throwable) {
					error = e
				}
			}
			items
		}
		for (item in items) {
			@Suppress("UNCHECKED_CAST")
			val observer = item.getAndSet(null) as F? ?: continue
			try {
				call(observer)
			}
			catch (e: Throwable) {
				error = collectError(error, e)
			}
		}
		if (this.items.isNotEmpty()) {
			try {
				clear()
			}
			catch (e: Throwable) {
				error = collectError(error, e)
			}
		}
		error?.let { throw it }
	}

	internal fun removeItem(item: Item) {
		synchronized(this) {
			val items = items
			val index = items.indexOfFirst { it === item }
			if (index != -1) removeAt(items, index)
		}
	}

	private fun removeAt(items: Array<Item>, index: Int) {
		if (items.size == 1) {
			this.items = EMPTY
			onEmpty?.invoke()
			return
		}
		val result = arrayOfNulls<Item>(items.size - 1)
		System.arraycopy(items, 0, result, 0, index)
		System.arraycopy(items, index + 1, result, index, result.size - index)
		@Suppress("UNCHECKED_CAST")
		this.items = result as Array<Item>
	}

	/**
	 * Holds the observer until it is removed; the removal is claimed by `getAndSet(null)`.
	 */
	internal class Item(private val depo: OperationDepo<*>, observer: Any) : AtomicReference<Any?>(observer), Cancelable {
		override fun cancel() {
			if (getAndSet(null) != null) depo.removeItem(this)
		}
	}

	internal companion object {
		val EMPTY = emptyArray<Item>()

		fun collectError(error: Throwable?, e: Throwable): Throwable {
			if (error == null) return e
			if (e !== error) error.addSuppressed(e)
			return error
		}
	}
}

class OperationDepo0(
	onFill: (() -> Unit)? = null,
	onEmpty: (() -> Unit)? = null,
) : OperationDepo<() -> Unit>(onFill, onEmpty), Operation0 {
	override fun invoke() = invokeObservers { it() }

	override fun invokeAndCancel() = invokeAndCancelObservers { it() }
}

class OperationDepo1<A>(
	onFill: (() -> Unit)? = null,
	onEmpty: (() -> Unit)? = null,
) : OperationDepo<(A) -> Unit>(onFill, onEmpty), Operation1<A> {
	override fun invoke(a: A) = invokeObservers { it(a) }

	override fun invokeAndCancel(a: A) = invokeAndCancelObservers { it(a) }
}

class OperationDepo2<A, B>(
	onFill: (() -> Unit)? = null,
	onEmpty: (() -> Unit)? = null,
) : OperationDepo<(A, B) -> Unit>(onFill, onEmpty), Operation2<A, B> {
	override fun invoke(a: A, b: B) = invokeObservers { it(a, b) }

	override fun invokeAndCancel(a: A, b: B) = invokeAndCancelObservers { it(a, b) }
}

class OperationDepo3<A, B, C>(
	onFill: (() -> Unit)? = null,
	onEmpty: (() -> Unit)? = null,
) : OperationDepo<(A, B, C) -> Unit>(onFill, onEmpty), Operation3<A, B, C> {
	override fun invoke(a: A, b: B, c: C) = invokeObservers { it(a, b, c) }

	override fun invokeAndCancel(a: A, b: B, c: C) = invokeAndCancelObservers { it(a, b, c) }
}

class OperationDepo4<A, B, C, D>(
	onFill: (() -> Unit)? = null,
	onEmpty: (() -> Unit)? = null,
) : OperationDepo<(A, B, C, D) -> Unit>(onFill, onEmpty), Operation4<A, B, C, D> {
	override fun invoke(a: A, b: B, c: C, d: D) = invokeObservers { it(a, b, c, d) }

	override fun invokeAndCancel(a: A, b: B, c: C, d: D) = invokeAndCancelObservers { it(a, b, c, d) }
}
