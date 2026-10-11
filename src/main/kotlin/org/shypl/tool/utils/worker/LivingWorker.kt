package org.shypl.tool.utils.worker

import org.shypl.tool.lang.alsoOnTrue
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.Assistant
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resumeWithException

/**
 * A [Worker] whose `*OnLive` methods run code only while it is [alive]. The inherited [Worker] methods are not affected.
 *
 * [die] takes effect at once if the worker is not working or is called on the working thread, otherwise it is queued
 * and takes effect after all previously passed tasks. A stopped assistant does not kill the worker, but a queued [die]
 * is discarded with the other queued tasks.
 */
class LivingWorker(
	assistant: Assistant,
	errorHandler: ErrorHandler,
) : Worker(assistant, errorHandler) {
	@Volatile private var _alive = true
	
	val alive
		get() = _alive
	
	fun die() {
		if (_alive) {
			if (accessible) {
				_alive = false
			}
			else {
				execute(::die)
			}
		}
	}
	
	inline fun accessOnLive(action: () -> Unit): Boolean {
		return (alive && accessible).alsoOnTrue {
			runTask(action)
		}
	}
	
	inline fun executeOnLive(crossinline task: () -> Unit) {
		if (alive) {
			execute {
				if (alive) {
					task()
				}
			}
		}
	}
	
	inline fun deferOnLive(crossinline task: () -> Unit) {
		if (alive) {
			defer {
				if (alive) {
					task()
				}
			}
		}
	}
	
	fun captureOnLive(): Boolean {
		if (alive && capture()) {
			if (alive) {
				return true
			}
			release()
		}
		return false
	}
	
	inline fun withCaptureOnLive(action: () -> Unit): Boolean {
		if (captureOnLive()) {
			try {
				runTask(action)
			}
			finally {
				release()
			}
			return true
		}
		return false
	}
	
	inline fun accessOrExecuteOnLive(crossinline action: () -> Unit) {
		if (alive) {
			if (accessible) {
				runTask(action)
			}
			else {
				execute {
					if (alive) {
						action()
					}
				}
			}
		}
	}
	
	inline fun accessOrExecuteOnLive(onAccess: () -> Unit, crossinline onExecute: () -> Unit) {
		if (alive) {
			if (accessible) {
				runTask(onAccess)
			}
			else {
				execute {
					if (alive) {
						onExecute()
					}
				}
			}
		}
	}
	
	inline fun accessOrDeferOnLive(crossinline action: () -> Unit) {
		if (alive) {
			if (accessible) {
				runTask(action)
			}
			else {
				defer {
					if (alive) {
						action()
					}
				}
			}
		}
	}
	
	inline fun accessOrDeferOnLive(onAccess: () -> Unit, crossinline onExecute: () -> Unit) {
		if (alive) {
			if (accessible) {
				runTask(onAccess)
			}
			else {
				defer {
					if (alive) {
						onExecute()
					}
				}
			}
		}
	}
	
	/**
	 * Executes the [task] as [executeOnLive] does and returns its result, or throws its error.
	 *
	 * Cancellation of the coroutine skips the task if it has not started yet. If the worker is dead (at the call or when
	 * the task starts) or the task is discarded because the assistant is stopped, an [IllegalStateException] is thrown.
	 */
	suspend inline fun <R> suspendExecuteOnLive(crossinline task: () -> R): R {
		return suspendCancellableCoroutine { continuation ->
			if (alive) {
				execute(object : ContinuationTask<R>(continuation) {
					override fun run(): R {
						check(alive) { "Worker is dead" }
						return task()
					}
				})
			}
			else {
				continuation.resumeWithException(IllegalStateException("Worker is dead"))
			}
		}
	}
}
