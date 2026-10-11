package org.shypl.tool.utils

fun interface Cancelable {
	fun cancel()
	
	companion object {
		@JvmStatic
		val DUMMY = Cancelable { }
		
		fun composite(vararg targets: Cancelable): Cancelable {
			return CompositeCancelable(targets.toList())
		}
	}
}

class MediatorCancelable(
	@Volatile private var target: Cancelable? = null,
) : Cancelable {
	override fun cancel() {
		release()?.cancel()
	}
	
	fun assign(target: Cancelable) {
		synchronized(this) {
			this.target = target
		}
	}
	
	fun release(): Cancelable? {
		synchronized(this) {
			val t = target
			target = null
			return t
		}
	}
}

/**
 * Fires all [targets] once, on the first call; later calls do nothing. Every target is fired even if some throw:
 * the first error is rethrown after all of them, the others are attached to it as suppressed.
 */
class CompositeCancelable(targets: Collection<Cancelable>) : Cancelable {
	private var targets: List<Cancelable>? = targets.toList()
	
	override fun cancel() {
		synchronized(this) { targets.also { targets = null } }?.forEachSafely(Cancelable::cancel)
	}
}

fun Cancelable.asCloseable(): Closeable {
	return CancelableInterrupter.AsCloseable(this)
}

fun Cancelable.asStoppable(): Stoppable {
	return CancelableInterrupter.AsStoppable(this)
}

private abstract class CancelableInterrupter(target: Cancelable) {
	
	@Volatile
	private var target: Cancelable? = target
	
	protected fun interrupt() {
		synchronized(this) {
			val t = target
			if (t != null) {
				target = null
				t
			}
			else null
		}?.cancel()
	}
	
	class AsCloseable(target: Cancelable) : CancelableInterrupter(target), Closeable {
		override fun close() {
			this.interrupt()
		}
	}
	
	class AsStoppable(target: Cancelable) : CancelableInterrupter(target), Stoppable {
		override fun stop() {
			this.interrupt()
		}
	}
}

/**
 * Calls [action] for every element even if some calls throw: the first error is rethrown after all calls,
 * the others are attached to it as suppressed.
 */
internal inline fun <T> List<T>.forEachSafely(action: (T) -> Unit) {
	var error: Throwable? = null
	for (element in this) {
		try {
			action(element)
		}
		catch (e: Throwable) {
			if (error == null) error = e else error.addSuppressed(e)
		}
	}
	if (error != null) {
		throw error
	}
}
