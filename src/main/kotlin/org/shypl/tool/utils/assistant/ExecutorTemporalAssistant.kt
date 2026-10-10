package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

/**
 * The [executor] should remove canceled tasks from its queue immediately. Otherwise a canceled task (and the code it holds)
 * stays in the queue until its planned time, so frequent rescheduling with long delays (as
 * [org.shypl.tool.utils.keeper.AbstractKeeper] does on every access) accumulates dead tasks and leaks memory.
 *
 * A [ScheduledThreadPoolExecutor] does it only with [ScheduledThreadPoolExecutor.setRemoveOnCancelPolicy] enabled,
 * which is off by default and is the owner's responsibility:
 * ```
 * val executor = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
 * ```
 * [java.util.concurrent.Executors.newSingleThreadScheduledExecutor] and
 * [java.util.concurrent.Executors.newScheduledThreadPool] don't enable it, and the former returns a wrapper
 * whose policy can't be changed at all, so create a [ScheduledThreadPoolExecutor] directly.
 */
open class ExecutorTemporalAssistant(
	executor: ScheduledExecutorService,
	errorHandler: ErrorHandler,
) : AbstractExecutorAssistant<ScheduledExecutorService>(executor, errorHandler), TemporalAssistant {
	
	override fun schedule(delay: Duration, code: () -> Unit): Cancelable {
		require(delay >= Duration.ZERO)
		
		return submit(code) { executor.schedule(it, delay.inWholeNanoseconds, TimeUnit.NANOSECONDS) }
	}
	
	override fun repeat(delay: Duration, code: () -> Unit): Cancelable {
		require(delay > Duration.ZERO)
		
		val n = delay.inWholeNanoseconds
		return submit(code) { executor.scheduleAtFixedRate(it, n, n, TimeUnit.NANOSECONDS) }
	}
}