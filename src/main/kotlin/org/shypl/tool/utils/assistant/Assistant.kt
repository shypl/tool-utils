package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable

interface Assistant {
	/**
	 * Executes the given code asynchronously.
	 *
	 * It is strictly required that the code must NOT be executed synchronously (inline) in the same call.
	 * Failure to do so may lead to stack overflow in [org.shypl.tool.utils.worker.Worker].
	 */
	fun execute(code: () -> Unit)
	
	/**
	 * Submits the given code for asynchronous execution and returns a [Cancelable] to cancel it.
	 *
	 * It is strictly required that the code must NOT be executed synchronously (inline) in the same call.
	 */
	fun charge(code: () -> Unit): Cancelable
}

