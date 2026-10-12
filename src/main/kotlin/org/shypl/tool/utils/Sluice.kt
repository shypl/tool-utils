package org.shypl.tool.utils

import org.shypl.tool.lang.alsoOnTrue
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock
import kotlin.concurrent.write

class Sluice(opened: Boolean = true) {
	private val lock = ReentrantReadWriteLock()
	
	@Volatile
	var opened = opened
		private set
	
	val passage: Lock
		get() = lock.readLock()
	
	fun open(): Boolean {
		return lock.write {
			alsoOnTrue(!opened) { opened = true }
		}
	}
	
	fun close(): Boolean {
		return lock.write {
			alsoOnTrue(opened) { opened = false }
		}
	}
	
	/**
	 * Runs [code] if the sluice is opened, holding [passage]: [open] / [close] wait until it ends.
	 * Returns `false` if the sluice is closed and [code] is not run.
	 *
	 * [code] must not call [open] / [close] of this sluice.
	 */
	inline fun pass(code: () -> Unit): Boolean {
		if (opened) {
			passage.withLock {
				if (opened) {
					code()
					return true
				}
			}
		}
		return false
	}
}