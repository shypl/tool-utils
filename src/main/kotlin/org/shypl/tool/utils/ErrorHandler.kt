package org.shypl.tool.utils

import org.shypl.tool.logging.Logging
import org.shypl.tool.logging.ownLogger

fun interface ErrorHandler {
	fun handleError(message: String, error: Throwable?)
	
	fun handleErrorFullSafety(message: String, error: Throwable? = null) {
		try {
			handleError(message, error)
		}
		catch (e: Throwable) {
			val m = "Error on handle error after '$message'" + (error?.let { "\n> Source cause:\n" + it.stackTraceToString().prependIndent(" ") } ?: "")
			try {
				Logging.ownLogger().error(m, e)
			}
			catch (_: Throwable) {
				System.err.println(
					m + "\n> Handle cause:\n" + e.stackTraceToString().prependIndent(" ")
				)
			}
		}
	}
}

/**
 * Runs [code], routing any error it throws to [handleErrorFullSafety].
 *
 * An [InterruptedException] restores the interrupt status of the current thread, so the interruption is not lost.
 */
inline fun ErrorHandler.protect(message: String, code: () -> Unit) {
	try {
		code()
	}
	catch (e: Throwable) {
		if (e is InterruptedException) Thread.currentThread().interrupt()
		handleErrorFullSafety(message, e)
	}
}

/**
 * Runs [code] as [protect] does, but a [fatal] error is rethrown after being reported (once per thread, see [markFatalErrorReported]).
 */
internal inline fun ErrorHandler.protectExceptFatal(message: () -> String, code: () -> Unit) {
	try {
		code()
	}
	catch (e: Throwable) {
		if (e is InterruptedException) Thread.currentThread().interrupt()
		if (!e.fatal || markFatalErrorReported(e)) handleErrorFullSafety(message(), e)
		if (e.fatal) throw e
	}
}

inline fun protect(code: () -> Unit, fail: (Throwable) -> Unit) {
	try {
		code()
	}
	catch (e: Throwable) {
		try {
			fail(e)
		}
		catch (n: Throwable) {
			System.err.println(
				"Nested error\n"
					+ "> Source cause:\n" + e.stackTraceToString().prependIndent(" ") + "\n"
					+ "> Handle cause:\n" + n.stackTraceToString().prependIndent(" ") + "\n"
			)
		}
	}
}