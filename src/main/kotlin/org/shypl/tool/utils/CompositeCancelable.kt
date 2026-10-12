package org.shypl.tool.utils

/**
 * Fires all [targets] once, on the first call; later calls do nothing. Every target is fired even if some throw:
 * the first error is rethrown after all of them, the others are attached to it as suppressed.
 */
class CompositeCancelable(targets: Collection<Cancelable>) : Cancelable {
	
	constructor(vararg targets: Cancelable) : this(targets.toList())
	
	private var targets: List<Cancelable>? = targets.toList()
	
	override fun cancel() {
		synchronized(this) { targets.also { targets = null } }?.forEachSafely(Cancelable::cancel)
	}
}