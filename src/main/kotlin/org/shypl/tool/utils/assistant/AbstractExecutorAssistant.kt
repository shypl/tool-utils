package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.handleErrorFullSafety
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor

/**
 * Executes code on [executor], routing its uncaught errors to [errorHandler].
 *
 * The [Assistant] guarantee (code never runs inside the call) is provided by the [executor], so it must never run
 * tasks on the submitting thread inside `execute` / `submit` / `schedule`: no direct (same-thread) executors and no
 * [ThreadPoolExecutor.CallerRunsPolicy] or similar rejection handlers. Standard [java.util.concurrent.Executors]
 * factories meet this, including zero delays of a [java.util.concurrent.ScheduledExecutorService].
 * If the [executor] still runs a task inside the submitting call, the code is not run, the violation is reported
 * to [errorHandler], and the code is discarded ([execute] returns `false`, the other methods return [AssistantTask.DUMMY]).
 *
 * The [executor] must reject tasks it can't accept by throwing [java.util.concurrent.RejectedExecutionException], as the
 * default [ThreadPoolExecutor.AbortPolicy] does. Code rejected this way is discarded the same way and the rejection
 * is reported to [errorHandler], unless it is caused by the [executor] shutdown. Policies that silently drop tasks
 * ([ThreadPoolExecutor.DiscardPolicy], [ThreadPoolExecutor.DiscardOldestPolicy]) lose code without any report, while
 * [execute] returns `true` and [charge] returns a scheduled [AssistantTask].
 *
 * The constructor throws an [IllegalArgumentException] if the [executor] is a [ThreadPoolExecutor] (including
 * [java.util.concurrent.ScheduledThreadPoolExecutor]) with [ThreadPoolExecutor.DiscardPolicy],
 * [ThreadPoolExecutor.DiscardOldestPolicy] or [ThreadPoolExecutor.CallerRunsPolicy]. Other executors, custom
 * rejection handlers and a policy changed after construction are not checked.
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
	
	init {
		if (executor is ThreadPoolExecutor) {
			val policy = executor.rejectedExecutionHandler
			require(policy !is ThreadPoolExecutor.DiscardPolicy && policy !is ThreadPoolExecutor.DiscardOldestPolicy && policy !is ThreadPoolExecutor.CallerRunsPolicy) {
				"Executor rejection policy ${policy.javaClass.name} loses code or runs it inside the submitting call"
			}
		}
	}
	
	override fun execute(code: () -> Unit): Boolean {
		if (!stopped) {
			val runner = CodeSafetyRunner(code, this, errorHandler)
			try {
				executor.execute(runner)
				return !runner.discarded
			}
			catch (e: RejectedExecutionException) {
				handleRejection(e)
			}
			finally {
				runner.submitted()
			}
		}
		return false
	}
	
	override fun charge(code: () -> Unit): AssistantTask {
		return submit(code) { executor.submit(it) }
	}
	
	protected fun submit(code: () -> Unit, action: (Runnable) -> Future<*>): AssistantTask {
		if (!stopped) {
			val runner = CodeSafetyRunner(code, this, errorHandler)
			try {
				val future = action(runner)
				if (!runner.discarded) return FutureAssistantTask(future)
			}
			catch (e: RejectedExecutionException) {
				handleRejection(e)
			}
			finally {
				runner.submitted()
			}
		}
		return AssistantTask.DUMMY
	}
	
	private fun handleRejection(error: RejectedExecutionException) {
		if (!stopped) errorHandler.handleErrorFullSafety("Assistant code rejected", error)
	}
}