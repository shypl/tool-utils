package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable
import kotlin.time.Duration

interface TemporalAssistant : Assistant {
	/**
	 * Executes the given code once after [delay], never inside this call (see [Assistant]), even if [delay] is zero.
	 *
	 * @throws IllegalArgumentException if [delay] is negative
	 */
	fun schedule(delay: Duration, code: () -> Unit): Cancelable
	
	/**
	 * Executes the given code repeatedly at a fixed rate until canceled, never inside this call (see [Assistant]).
	 *
	 * The first run starts after [delay], each next one is planned [delay] after the planned start of the previous one,
	 * regardless of how long the runs take. Runs never overlap: if a run takes longer than [delay], the next one starts
	 * right after it, and the missed runs are executed back-to-back to catch up with the schedule.
	 *
	 * @throws IllegalArgumentException if [delay] is not positive
	 */
	fun repeat(delay: Duration, code: () -> Unit): Cancelable
}