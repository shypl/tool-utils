package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable
import kotlin.time.Clock
import kotlin.time.Instant

interface ClockAssistant : TemporalAssistant {
	val clock: Clock
	
	/**
	 * Executes the given code once at [point] by [clock], never inside this call (see [Assistant]).
	 * A point in the past executes the code as soon as possible.
	 */
	fun schedule(point: Instant, code: () -> Unit): Cancelable
}