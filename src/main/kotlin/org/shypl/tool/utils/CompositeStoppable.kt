package org.shypl.tool.utils

/**
 * Fires all [targets] once, on the first call; later calls do nothing. Every target is fired even if some throw:
 * the first error is rethrown after all of them, the others are attached to it as suppressed.
 */
class CompositeStoppable(targets: Collection<Stoppable>) : Stoppable {
	
	constructor(vararg targets: Stoppable): this(targets.toList())
	
	private var targets: List<Stoppable>? = targets.toList()
	
	override fun stop() {
		synchronized(this) { targets.also { targets = null } }?.forEachSafely(Stoppable::stop)
	}
}