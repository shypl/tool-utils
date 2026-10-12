package org.shypl.tool.utils

/**
 * [Cancelable] for a target that becomes known later: lets a handle be given out before the thing it cancels exists.
 *
 * Fires once: the first [cancel] cancels the assigned target, or, if there is none yet, makes [assign] cancel it
 * right away; later calls do nothing. The target is canceled outside the lock, errors propagate to the caller.
 */
class LateCancelable(
	private var target: Cancelable? = null,
) : Cancelable {
	
	private var canceled: Boolean = false
	
	override fun cancel() {
		synchronized(this) {
			if (canceled) return
			canceled = true
			target.also { target = null }
		}?.cancel()
	}
	
	/**
	 * Assigns the [target], or cancels it right away if this is already canceled.
	 *
	 * @throws IllegalStateException if a target is already assigned and not canceled yet.
	 */
	fun assign(target: Cancelable) {
		synchronized(this) {
			if (!canceled) {
				check(this.target == null) { "Target already assigned" }
				this.target = target
				return
			}
		}
		target.cancel()
	}
}