package org.shypl.tool.utils

typealias Closeable = java.io.Closeable

val Closeable_DUMMY = Closeable { }

class CompositeCloseable(targets: Collection<Closeable>) : Closeable {
	private val targets = targets.toMutableList()
	
	override fun close() {
		targets.forEach(Closeable::close)
		targets.clear()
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