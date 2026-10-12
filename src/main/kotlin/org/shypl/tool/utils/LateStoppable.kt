package org.shypl.tool.utils

/**
 * [Stoppable] for a target that becomes known later: lets a handle be given out before the thing it stops exists.
 *
 * Fires once: the first [stop] stops the assigned target, or, if there is none yet, makes [assign] stop it
 * right away; later calls do nothing. The target is stopped outside the lock, errors propagate to the caller.
 */
class LateStoppable(
	private var target: Stoppable? = null,
) : Stoppable {
	
	private var stopped: Boolean = false
	
	override fun stop() {
		synchronized(this) {
			if (stopped) return
			stopped = true
			target.also { target = null }
		}?.stop()
	}
	
	/**
	 * Assigns the [target], or stops it right away if this is already stopped.
	 *
	 * @throws IllegalStateException if a target is already assigned and not stopped yet.
	 */
	fun assign(target: Stoppable) {
		synchronized(this) {
			if (!stopped) {
				check(this.target == null) { "Target already assigned" }
				this.target = target
				return
			}
		}
		target.stop()
	}
}