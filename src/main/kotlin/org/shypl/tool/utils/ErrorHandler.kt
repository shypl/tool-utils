package org.shypl.tool.utils

import org.shypl.tool.logging.Logging
import org.shypl.tool.logging.ownLogger

fun interface ErrorHandler {
	fun handleError(message: String, error: Throwable?)

	/**
	 * Calls [handleError]; an error of the handler itself goes to the logger ([System.err] if the logger fails too),
	 * never to the caller.
	 */
	fun handleErrorFullSafety(message: String, error: Throwable? = null) {
		try {
			handleError(message, error)
		}
		catch (e: Throwable) {
			logErrorFullSafety(
				"Error on handle error after '$message'" + (error?.let { "\n> Source cause:\n" + it.stackTraceToString().prependIndent(" ") } ?: ""),
				e
			)
		}
	}
}

/**
 * `true` for errors after which the JVM may be unable to continue: a [VirtualMachineError] except [StackOverflowError].
 * Such errors are reported and rethrown rather than swallowed.
 */
val Throwable.fatal: Boolean
	get() = this is VirtualMachineError && this !is StackOverflowError

/**
 * Handles an [error] caught by the caller:
 * - an [InterruptedException] restores the interrupt status of the current thread, so the interruption is not lost;
 * - the [error] is reported to [handleErrorFullSafety], a [fatal] one only once per thread, so the layers it is
 *   rethrown through (e.g. [org.shypl.tool.utils.worker.Worker] inside [org.shypl.tool.utils.assistant.Assistant] code)
 *   do not report it again;
 * - a [fatal] error is rethrown.
 */
fun ErrorHandler.handleCaughtError(message: String, error: Throwable) {
	if (error is InterruptedException) Thread.currentThread().interrupt()
	if (!error.fatal || markFatalErrorReported(error)) handleErrorFullSafety(message, error)
	if (error.fatal) throw error
}

/**
 * Runs [code], routing any error it throws to [handleCaughtError]: a [fatal] error is rethrown after being reported.
 *
 * The [message] is built only if an error occurs. It must only build a string (literals, templates of plain values)
 * and must not run code that may throw: it is called unprotected inside the `catch`, so an exception from it
 * escapes to the caller and the original error is lost.
 */
inline fun ErrorHandler.protect(message: () -> String, code: () -> Unit) {
	try {
		code()
	}
	catch (e: Throwable) {
		handleCaughtError(message(), e)
	}
}

/**
 * Runs [code], passing any error it throws to [fail]; an error of [fail] itself goes to the logger
 * ([System.err] if the logger fails too). A [fatal] error is rethrown after [fail].
 */
inline fun protect(code: () -> Unit, fail: (Throwable) -> Unit) {
	try {
		code()
	}
	catch (e: Throwable) {
		try {
			fail(e)
		}
		catch (n: Throwable) {
			logErrorFullSafety("Nested error\n> Source cause:\n" + e.stackTraceToString().prependIndent(" "), n)
		}
		if (e.fatal) throw e
	}
}

/**
 * Logs the [error] by the own logger, or prints it to [System.err] if the logger fails. Never throws.
 */
@PublishedApi
internal fun logErrorFullSafety(message: String, error: Throwable) {
	try {
		Logging.ownLogger().error(message, error)
	}
	catch (_: Throwable) {
		try {
			System.err.println(message + "\n> Handle cause:\n" + error.stackTraceToString().prependIndent(" "))
		}
		catch (_: Throwable) {
		}
	}
}

private val reportedFatalError = ThreadLocal<Throwable>()

/**
 * Marks the [fatal] [error] as reported on the current thread. Returns `false` if it is already reported.
 */
private fun markFatalErrorReported(error: Throwable): Boolean {
	if (reportedFatalError.get() === error) return false
	reportedFatalError.set(error)
	return true
}
