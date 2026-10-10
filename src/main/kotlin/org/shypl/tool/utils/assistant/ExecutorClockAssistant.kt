package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import java.util.concurrent.ScheduledExecutorService
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

class ExecutorClockAssistant(
	override val clock: Clock,
	executor: ScheduledExecutorService,
	errorHandler: ErrorHandler,
) : ExecutorTemporalAssistant(executor, errorHandler), ClockAssistant {
	override fun schedule(point: Instant, code: () -> Unit): Cancelable {
		return schedule((point - clock.now()).coerceAtLeast(Duration.ZERO), code)
	}
}