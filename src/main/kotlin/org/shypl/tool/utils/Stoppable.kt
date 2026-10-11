package org.shypl.tool.utils


fun interface Stoppable {
	fun stop()
	
	companion object {
		@JvmStatic
		val DUMMY = Stoppable { }
		
		fun composite(vararg targets: Stoppable): Stoppable {
			return CompositeStoppable(targets.toList())
		}
	}
}

class MediatorStoppable(
	@Volatile private var target: Stoppable? = null,
) : Stoppable {
	override fun stop() {
		release()?.stop()
	}
	
	fun assign(target: Stoppable) {
		synchronized(this) {
			this.target = target
		}
	}
	
	fun release(): Stoppable? {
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
class CompositeStoppable(targets: Collection<Stoppable>) : Stoppable {
	private var targets: List<Stoppable>? = targets.toList()
	
	override fun stop() {
		synchronized(this) { targets.also { targets = null } }?.forEachSafely(Stoppable::stop)
	}
}


fun Stoppable.asCloseable(): Closeable {
	return StoppableInterrupter.AsCloseable(this)
}

fun Stoppable.asCancelable(): Cancelable {
	return StoppableInterrupter.AsCancelable(this)
}

private abstract class StoppableInterrupter(target: Stoppable) {
	
	@Volatile
	private var target: Stoppable? = target
	
	protected fun interrupt() {
		synchronized(this) {
			val t = target
			if (t != null) {
				target = null
				t
			}
			else null
		}?.stop()
	}
	
	class AsCloseable(target: Stoppable) : StoppableInterrupter(target), Closeable {
		override fun close() {
			this.interrupt()
		}
	}
	
	class AsCancelable(target: Stoppable) : StoppableInterrupter(target), Cancelable {
		override fun cancel() {
			this.interrupt()
		}
	}
}
