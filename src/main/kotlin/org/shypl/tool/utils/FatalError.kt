package org.shypl.tool.utils

/**
 * `true` for errors after which the JVM may be unable to continue: a [VirtualMachineError] except [StackOverflowError].
 * Such errors are reported and rethrown rather than swallowed.
 */
internal val Throwable.fatal: Boolean
	get() = this is VirtualMachineError && this !is StackOverflowError

private val reportedFatalError = ThreadLocal<Throwable>()

/**
 * Marks the [fatal] [error] as reported on the current thread, so that the layers it is rethrown through
 * (e.g. [org.shypl.tool.utils.worker.Worker] inside [org.shypl.tool.utils.assistant.Assistant] code) report it once.
 *
 * Returns `false` if it is already reported.
 */
internal fun markFatalErrorReported(error: Throwable): Boolean {
	if (reportedFatalError.get() === error) return false
	reportedFatalError.set(error)
	return true
}