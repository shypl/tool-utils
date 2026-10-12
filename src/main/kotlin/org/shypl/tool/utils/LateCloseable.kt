package org.shypl.tool.utils

/**
 * [Closeable] for a target that becomes known later: lets a handle be given out before the thing it closes exists.
 *
 * Fires once: the first [close] closes the assigned target, or, if there is none yet, makes [assign] close it
 * right away; later calls do nothing. The target is closed outside the lock, errors propagate to the caller.
 */
class LateCloseable(
	private var target: Closeable? = null,
) : Closeable {
	
	private var closed: Boolean = false
	
	override fun close() {
		synchronized(this) {
			if (closed) return
			closed = true
			target.also { target = null }
		}?.close()
	}
	
	/**
	 * Assigns the [target], or closes it right away if this is already closed.
	 *
	 * @throws IllegalStateException if a target is already assigned and not closed yet.
	 */
	fun assign(target: Closeable) {
		synchronized(this) {
			if (!closed) {
				check(this.target == null) { "Target already assigned" }
				this.target = target
				return
			}
		}
		target.close()
	}
}