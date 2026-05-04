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

class CompositeStoppable(targets: Collection<Stoppable>) : Stoppable {
	private val targets = targets.toMutableList()
	
	override fun stop() {
		targets.forEach(Stoppable::stop)
		targets.clear()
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
