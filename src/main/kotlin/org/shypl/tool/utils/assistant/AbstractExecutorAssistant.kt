package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.asCancelable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException

/**
 * Executes code on [executor], routing its uncaught errors to [errorHandler].
 *
 * The [Assistant] guarantee (code never runs inside the call) is provided by the [executor], so it must never run
 * tasks on the submitting thread inside `execute` / `submit` / `schedule`: no direct (same-thread) executors and no
 * [java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy] or similar rejection handlers. Standard
 * [java.util.concurrent.Executors] factories meet this, including zero delays of a [java.util.concurrent.ScheduledExecutorService].
 * If the [executor] still runs a task inside the submitting call, the code is not run and the violation is reported
 * to [errorHandler].
 *
 * The [executor] must reject tasks it can't accept by throwing [java.util.concurrent.RejectedExecutionException], as the
 * default [java.util.concurrent.ThreadPoolExecutor.AbortPolicy] does. Code rejected this way is discarded and the rejection
 * is reported to [errorHandler], unless it is caused by the [executor] shutdown. Policies that silently drop tasks
 * ([java.util.concurrent.ThreadPoolExecutor.DiscardPolicy], [java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy])
 * lose code without any report, and [charge] then returns a [Cancelable] of code that never runs.
 *
 * Errors thrown by the code are reported to [errorHandler]. An [InterruptedException] restores the interrupt status of
 * the thread and is not reported once the assistant is [stopped]. A [VirtualMachineError] (except [StackOverflowError])
 * is reported and rethrown to the [executor]: it terminates the thread of a plain task and stops a periodic one.
 *
 * The assistant is [stopped] once the [executor] is shut down. What happens to the code accepted before depends
 * on how the [executor] was shut down:
 * - [ExecutorService.shutdown]: accepted code still runs, including delayed code of a
 *   [java.util.concurrent.ScheduledThreadPoolExecutor] (unless its `executeExistingDelayedTasksAfterShutdownPolicy`
 *   is disabled), but periodic code ([ExecutorTemporalAssistant.repeat]) stops (unless its
 *   `continueExistingPeriodicTasksAfterShutdownPolicy` is enabled);
 * - [ExecutorService.shutdownNow]: all code not started yet is dropped without any report.
 *
 * If accepted code must run (e.g. [org.shypl.tool.utils.keeper.AbstractKeeper] flushes that save entities), shut
 * the [executor] down with [ExecutorService.shutdown] and wait for its termination, e.g. by
 * [org.shypl.tool.utils.shutdownGracefully] with an [ErrorHandler] to get a report of the code dropped after the timeout.
 */
abstract class AbstractExecutorAssistant<E : ExecutorService>(
	protected val executor: E,
	private val errorHandler: ErrorHandler,
) : Assistant {
	
	override val stopped: Boolean
		get() = executor.isShutdown
	
	override fun execute(code: () -> Unit) {
		if (stopped) return
		val runner = CodeSafetyRunner(code, this, errorHandler)
		try {
			executor.execute(runner)
		}
		catch (e: RejectedExecutionException) {
			handleRejection(e)
		}
		finally {
			runner.submitted()
		}
	}
	
	override fun charge(code: () -> Unit): Cancelable {
		return submit(code) { executor.submit(it) }
	}
	
	protected fun submit(code: () -> Unit, action: (Runnable) -> Future<*>): Cancelable {
		if (stopped) return Cancelable.DUMMY
		val runner = CodeSafetyRunner(code, this, errorHandler)
		return try {
			action(runner).asCancelable()
		}
		catch (e: RejectedExecutionException) {
			handleRejection(e)
			Cancelable.DUMMY
		}
		finally {
			runner.submitted()
		}
	}
	
	private fun handleRejection(error: RejectedExecutionException) {
		if (!stopped) errorHandler.handleErrorFullSafety("Assistant code rejected", error)
	}
}