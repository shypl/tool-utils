package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.asCancelable
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

open class ExecutorTemporalAssistant(
	executor: ScheduledExecutorService,
	errorHandler: ErrorHandler,
) : AbstractExecutorAssistant<ScheduledExecutorService>(executor, errorHandler), TemporalAssistant {
	
	override fun schedule(delay: Duration, code: () -> Unit): Cancelable {
		require(delay >= Duration.ZERO)
		
		if (executor.isShutdown) return Cancelable.DUMMY
		
		return executor.schedule(createCodeSafetyRunner(code), delay.inWholeNanoseconds, TimeUnit.NANOSECONDS).asCancelable()
	}
	
	override fun repeat(delay: Duration, code: () -> Unit): Cancelable {
		require(delay > Duration.ZERO)
		
		if (executor.isShutdown) return Cancelable.DUMMY
		
		val n = delay.inWholeNanoseconds
		return executor.scheduleAtFixedRate(createCodeSafetyRunner(code), n, n, TimeUnit.NANOSECONDS).asCancelable()
	}
}