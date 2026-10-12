package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.handleCaughtError
import org.shypl.tool.utils.handleErrorFullSafety

/**
 * Runs code protected by [errorHandler]:
 * - keeps the [Assistant] guarantee: if the executor runs it on the submitting thread before [submitted] is called
 *   (inside the submitting call), the code is discarded ([discarded] becomes `true`) and the violation is reported;
 * - an [InterruptedException] restores the interrupt status of the thread; it is not reported if the [assistant]
 *   is already stopped, as it is an expected interruption on executor shutdown;
 * - any other error is reported and never reaches the executor, so a periodic task keeps running.
 */
internal class CodeSafetyRunner(
	private val code: () -> Unit,
	private val assistant: Assistant,
	private val errorHandler: ErrorHandler,
) : Runnable {
	private var submitter: Thread? = Thread.currentThread()
	
	/**
	 * `true` if the code was discarded inside the submitting call. Written and read on the submitting thread only.
	 */
	var discarded = false
		private set
	
	fun submitted() {
		submitter = null
	}
	
	override fun run() {
		if (submitter === Thread.currentThread()) {
			discarded = true
			errorHandler.handleErrorFullSafety("Assistant code discarded: executor ran it inside the submitting call")
			return
		}
		try {
			code()
		}
		catch (e: Throwable) {
			if (e is InterruptedException && assistant.stopped) {
				Thread.currentThread().interrupt()
				return
			}
			errorHandler.handleCaughtError("Assistant run code uncaught error", e)
		}
	}
}