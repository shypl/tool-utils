package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.ErrorHandler

/**
 * Runs code protected by [errorHandler]:
 * - keeps the [Assistant] guarantee: if the executor runs it on the submitting thread before [submitted] is called
 *   (inside the submitting call), the code is discarded and the violation is reported;
 * - an [InterruptedException] restores the interrupt status of the thread; it is not reported if the [assistant]
 *   is already stopped, as it is an expected interruption on executor shutdown;
 * - a [VirtualMachineError] (except [StackOverflowError]) is reported and rethrown, as the JVM may be unable to continue:
 *   the executor stops a periodic task, and terminates the thread of a plain one.
 */
internal class CodeSafetyRunner(
	private val code: () -> Unit,
	private val assistant: Assistant,
	private val errorHandler: ErrorHandler,
) : Runnable {
	private var submitter: Thread? = Thread.currentThread()
	
	fun submitted() {
		submitter = null
	}
	
	override fun run() {
		if (submitter === Thread.currentThread()) {
			errorHandler.handleErrorFullSafety("Assistant code discarded: executor ran it inside the submitting call")
			return
		}
		try {
			code()
		}
		catch (e: Throwable) {
			if (e is InterruptedException) {
				Thread.currentThread().interrupt()
				if (assistant.stopped) return
			}
			errorHandler.handleErrorFullSafety("Assistant run code uncaught error", e)
			if (e is VirtualMachineError && e !is StackOverflowError) throw e
		}
	}
}