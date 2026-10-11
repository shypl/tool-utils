package org.shypl.tool.utils.pool

import org.shypl.tool.utils.Closeable

interface ObjectPool<T : Any> : Closeable {
	/**
	 * Takes an idle instance or produces a new one.
	 * @throws IllegalStateException if the pool is closed
	 */
	fun take(): T
	
	/**
	 * Returns a healthy instance to the pool. If the instance cannot be pooled or its clearing fails, it is disposed.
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

inline fun <T : Any, R> ObjectPool<T>.use(code: (T) -> R): R {
	val instance = take()
	val result = try {
		code(instance)
	}
	catch (e: Throwable) {
		try {
			discard(instance)
		}
		catch (d: Throwable) {
			e.addSuppressed(d)
		}
		throw e
	}
	back(instance)
	return result
}
