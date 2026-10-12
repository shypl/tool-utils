package org.shypl.tool.utils

import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

/**
 * Shuts the executor down gracefully: [ExecutorService.shutdown] and waits [timeout] for the accepted tasks to finish,
 * then [ExecutorService.shutdownNow] and waits [timeout] again.
 *
 * Returns `false` if the executor has not terminated. If the waiting thread is interrupted, calls
 * [ExecutorService.shutdownNow], restores the interrupt status and returns without waiting.
 */
fun ExecutorService.shutdownGracefully(timeout: Duration): Boolean {
	return shutdownGracefully(timeout, null)
}

/**
 * Same as [shutdownGracefully], but reports to [errorHandler] if [ExecutorService.shutdownNow] dropped accepted tasks
 * that never ran. Canceled tasks (a canceled [Future] left in the queue) are not counted as dropped.
 */
fun ExecutorService.shutdownGracefully(timeout: Duration, errorHandler: ErrorHandler?): Boolean {
	shutdown()
	try {
		if (!awaitTermination(timeout.inWholeNanoseconds, TimeUnit.NANOSECONDS)) {
			reportDropped(shutdownNow(), errorHandler)
			
			if (!awaitTermination(timeout.inWholeNanoseconds, TimeUnit.NANOSECONDS)) {
				return false
			}
		}
	}
	catch (_: InterruptedException) {
		Thread.currentThread().interrupt()
		reportDropped(shutdownNow(), errorHandler)
		return isTerminated
	}
	return true
}

private fun reportDropped(tasks: List<Runnable>, errorHandler: ErrorHandler?) {
	if (errorHandler != null && tasks.any { !(it is Future<*> && it.isCancelled) }) {
		errorHandler.handleErrorFullSafety("Executor shutdown dropped accepted tasks")
	}
}