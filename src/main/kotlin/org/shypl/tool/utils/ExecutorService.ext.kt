package org.shypl.tool.utils

import java.util.concurrent.ExecutorService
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
 * Same as [shutdownGracefully], but reports to [errorHandler] the number of accepted tasks
 * dropped by [ExecutorService.shutdownNow] and never run.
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
		reportDropped(shutdownNow(), errorHandler)
		Thread.currentThread().interrupt()
		return isTerminated
	}
	return true
}

private fun reportDropped(tasks: List<Runnable>, errorHandler: ErrorHandler?) {
	if (errorHandler != null && tasks.isNotEmpty()) {
		errorHandler.handleErrorFullSafety("Executor shutdown dropped ${tasks.size} accepted tasks")
	}
}