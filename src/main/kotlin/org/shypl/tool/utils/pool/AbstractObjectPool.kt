package org.shypl.tool.utils.pool

abstract class AbstractObjectPool<T : Any>(private val allocator: ObjectAllocator<T>) : ObjectPool<T> {
	override fun discard(instance: T) {
		disposeInstance(instance)
	}
	
	protected fun produceInstance(): T {
		return allocator.produceInstance()
	}
	
	protected fun clearInstance(instance: T) {
		allocator.clearInstance(instance)
	}
	
	protected fun disposeInstance(instance: T) {
		allocator.disposeInstance(instance)
	}
	
	/**
	 * Disposes an instance after [cause], attaching a disposal failure to [cause] as suppressed.
	 */
	protected fun disposeInstance(instance: T, cause: Throwable) {
		try {
			allocator.disposeInstance(instance)
		}
		catch (e: Throwable) {
			cause.addSuppressed(e)
		}
	}
}
