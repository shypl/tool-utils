package org.shypl.tool.utils

typealias Closeable = java.io.Closeable

val Closeable_DUMMY = Closeable { }

/**
 * Fires all [targets] once, on the first call; later calls do nothing. Every target is fired even if some throw:
 * the first error is rethrown after all of them, the others are attached to it as suppressed.
 */
class CompositeCloseable(targets: Collection<Closeable>) : Closeable {
	private var targets: List<Closeable>? = targets.toList()
	
	override fun close() {
		synchronized(this) { targets.also { targets = null } }?.forEachSafely(Closeable::close)
	}
}

fun Closeable.asCancelable(): Cancelable {
	return CloseableInterrupter.AsCancelable(this)
}

fun Closeable.asStoppable(): Stoppable {
	return CloseableInterrupter.AsStoppable(this)
}

private abstract class CloseableInterrupter(target: Closeable) {
	
	@Volatile
	private var target: Closeable? = target
	
	protected fun interrupt() {
		synchronized(this) {
			val t = target
			if (t != null) {
				target = null
				t
			}
			else null
		}?.close()
	}
	
	class AsCancelable(target: Closeable) : CloseableInterrupter(target), Cancelable {
		override fun cancel() {
			this.interrupt()
		}
	}
	
	class AsStoppable(target: Closeable) : CloseableInterrupter(target), Stoppable {
		override fun stop() {
			this.interrupt()
		}
	}
}