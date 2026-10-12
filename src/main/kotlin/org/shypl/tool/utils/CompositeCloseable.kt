package org.shypl.tool.utils

/**
 * Fires all [targets] once, on the first call; later calls do nothing. Every target is fired even if some throw:
 * the first error is rethrown after all of them, the others are attached to it as suppressed.
 */
class CompositeCloseable(targets: Collection<Closeable>) : Closeable {
	
	constructor(vararg targets: Closeable) : this(targets.toList())
	
	private var targets: List<Closeable>? = targets.toList()
	
	override fun close() {
		synchronized(this) { targets.also { targets = null } }?.forEachSafely(Closeable::close)
	}
}