package org.shypl.tool.utils.assistant

/**
 * Runs code deferred.
 *
 * ## Main guarantee: never now
 *
 * Code passed to an assistant ([execute], [charge], [TemporalAssistant.schedule], [TemporalAssistant.repeat],
 * [ClockAssistant.schedule]) is NEVER run synchronously inside that call. It always runs later, in one of the ways:
 * - on another thread;
 * - on the same thread, but only after the current call stack has unwound (at the end of the current tick, as an event loop does);
 * - at a moment in the future.
 *
 * The guarantee holds for all arguments: a zero delay or a point in the past mean "as soon as possible", never "now".
 * When the call returns, the code may have already started on another thread, but it has never been run by the call itself.
 *
 * Callers are built on this guarantee and must be able to rely on it unconditionally:
 * - code may be passed while the caller holds a lock or is in the middle of a state change, without the risk that the code
 *   runs inside that critical section or observes the half-changed state;
 * - code may be chained through an assistant (each run passes the next one) without growing the stack:
 *   [org.shypl.tool.utils.worker.Worker] schedules each next task through [execute], and synchronous execution would overflow its stack.
 *
 * Implementations must ensure the guarantee themselves; it can't be shifted to callers. An implementation that is unable
 * to defer the code must not run it either.
 *
 * ## Other rules
 *
 * - Errors thrown by the code are not propagated to the caller, the implementation handles them itself.
 * - Once [stopped], an assistant discards all passed code: [execute] returns `false`, the other methods return
 *   [AssistantTask.DUMMY].
 */
interface Assistant {
	/**
	 * `true` once the assistant no longer accepts code: [execute] returns `false` and [charge] returns [AssistantTask.DUMMY].
	 *
	 * Code accepted before the stop is not guaranteed to run: it depends on the implementation and on how it was stopped
	 * (see [AbstractExecutorAssistant] for executor-based ones).
	 */
	val stopped: Boolean
	
	/**
	 * Executes the given code deferred, never inside this call (see [Assistant]).
	 *
	 * Returns `true` if the code is accepted, `false` if it is discarded (the assistant is [stopped] or rejected it).
	 */
	fun execute(code: () -> Unit): Boolean
	
	/**
	 * Executes the given code deferred, never inside this call (see [Assistant]), and returns an [AssistantTask] to cancel it.
	 *
	 * If the code is discarded (the assistant is [stopped] or rejected it), returns [AssistantTask.DUMMY]
	 * whose [AssistantTask.scheduled] is `false`.
	 */
	fun charge(code: () -> Unit): AssistantTask
}