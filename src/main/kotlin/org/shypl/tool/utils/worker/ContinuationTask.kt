package org.shypl.tool.utils.worker

import kotlinx.coroutines.CancellableContinuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * A task of [Worker.suspendExecute]: resumes the [continuation] with the result or the error of [run],
 * skips [run] if the coroutine is already canceled, and fails the coroutine if the task is discarded.
 */
@PublishedApi
internal abstract class ContinuationTask<R>(
	private val continuation: CancellableContinuation<R>,
) : () -> Unit {
	abstract fun run(): R
	
	override fun invoke() {
		if (!continuation.isActive) {
			return
		}
		val result = try {
			run()
		}
		catch (e: Throwable) {
			if (e is InterruptedException) {
				Thread.currentThread().interrupt()
			}
			continuation.resumeWithException(e)
			return
		}
		continuation.resume(result)
	}
	
	fun discard(reason: String) {
		continuation.resumeWithException(IllegalStateException("Worker task discarded: $reason"))
	}
}