package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable
import kotlin.time.Duration

interface TemporalAssistant : Assistant {
	fun schedule(delay: Duration, code: () -> Unit): Cancelable
	
	fun repeat(delay: Duration, code: () -> Unit): Cancelable
}