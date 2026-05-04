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

class CompositeCancelable(targets: Collection<Cancelable>) : Cancelable {
	private val targets = targets.toMutableList()
	
	override fun cancel() {
		targets.forEach(Cancelable::cancel)
		targets.clear()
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
