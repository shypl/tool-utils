package org.shypl.tool.utils

import org.shypl.tool.logging.Logging

fun interface ErrorHandler {
	fun handleError(message: String, error: Throwable?)
	
	companion object {
		/**
		 * Logs the [error] by the own logger, or prints it to [System.err] if the logger fails. Never throws.
		 */
		fun logErrorFullSafety(message: String, error: Throwable) {
			try {
				Logging.getLogger(ErrorHandler::class).error(message, error)
			}
			catch (_: Throwable) {
				try {
					System.err.println(message + "\n> Handle cause:\n" + error.stackTraceToString().prependIndent(" "))
				}
				catch (_: Throwable) {
				}
			}
		}

		/**
		 * Runs [finalizer] after a caught [error] and rethrows [error]; an error of the [finalizer] is attached to
		 * [error] as suppressed instead of replacing it.
		 */
		inline fun rethrowAfter(error: Throwable, finalizer: () -> Unit): Nothing {
			try {
				finalizer()
			}
			catch (e: Throwable) {
				if (e !== error) error.addSuppressed(e)
			}
			throw error
		}
	}
}

/**
 * Calls [ErrorHandler.handleError]; an error of the handler itself goes to the logger ([System.err] if the logger
 * fails too), never to the caller.
 */
fun ErrorHandler.handleErrorFullSafety(message: String, error: Throwable? = null) {
	try {
		handleError(message, error)
	}
	catch (e: Throwable) {
		ErrorHandler.logErrorFullSafety(
			"Error on handle error after '$message'" + (error?.let { "\n> Source cause:\n" + it.stackTraceToString().prependIndent(" ") } ?: ""),
			e
		)
	}
}

/**
 * Handles an [error] caught by the caller: reports it to [handleErrorFullSafety], an [InterruptedException] also
 * restores the interrupt status of the current thread, so the interruption is not lost. Never throws.
 *
 * Any [Throwable] is handled the same way, [VirtualMachineError] too: reacting to it (e.g. halting the JVM) is
 * up to the application, by its error handler or by `-XX:+ExitOnOutOfMemoryError`.
 */
fun ErrorHandler.handleCaughtError(message: String, error: Throwable) {
	if (error is InterruptedException) Thread.currentThread().interrupt()
	handleErrorFullSafety(message, error)
}

/**
 * Runs [code], routing any error it throws to [handleCaughtError]. Never throws, except an error of [message].
 *
 * The [message] is built only if an error occurs. It must only build a string (literals, templates of plain values)
 * and must not run code that may throw: it is called unprotected inside the `catch`, so an exception from it
 * escapes to the caller and the original error is lost.
 */
inline fun ErrorHandler.catching(message: () -> String, code: () -> Unit) {
	try {
		code()
	}
	catch (e: Throwable) {
		handleCaughtError(message(), e)
	}
}
