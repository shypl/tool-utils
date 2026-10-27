package org.shypl.tool.utils.pool

import org.shypl.tool.utils.Closeable
import org.shypl.tool.utils.ErrorHandler

interface ObjectPool<T : Any> : Closeable {
	/**
	 * Takes an idle instance or produces a new one.
	 * @throws IllegalStateException if the pool is closed
	 */
	fun take(): T
	
	/**
	 * Returns a healthy instance to the pool. If the instance cannot be pooled, it is disposed.
	 * If its clearing fails, it is disposed too and the clearing error is rethrown.
	 */
	fun back(instance: T)
	
	/**
	 * Disposes an instance taken from the pool without returning it, e.g. when it may be in a broken state.
	 */
	fun discard(instance: T)
	
	/**
	 * Disposes all idle instances. The pool stays usable.
	 */
	fun clear()
	
	/**
	 * Disposes all idle instances and closes the pool: [take] fails, instances passed to [back] are disposed.
	 */
	override fun close()
}

/**
 * Runs [code] with an instance taken from the pool: returns it to the pool ([ObjectPool.back]) after [code],
 * including a non-local exit (`return`, `break`, `continue`), or discards it ([ObjectPool.discard]) if [code] throws.
 */
inline fun <T : Any, R> ObjectPool<T>.use(code: (T) -> R): R {
	val instance = take()
	var failed = false
	try {
		return code(instance)
	}
	catch (e: Throwable) {
		failed = true
		ErrorHandler.rethrowAfter(e) { discard(instance) }
	}
	finally {
		if (!failed) back(instance)
	}
}
