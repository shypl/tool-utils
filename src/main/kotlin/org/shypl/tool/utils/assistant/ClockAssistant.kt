package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable
import kotlin.time.Clock
import kotlin.time.Instant

interface ClockAssistant : TemporalAssistant {
	val clock: Clock
	
	fun schedule(point: Instant, code: () -> Unit): Cancelable
}