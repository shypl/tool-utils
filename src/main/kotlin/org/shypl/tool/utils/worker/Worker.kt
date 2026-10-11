package org.shypl.tool.utils.worker

import kotlinx.coroutines.suspendCancellableCoroutine
import org.shypl.tool.lang.alsoOnFalse
import org.shypl.tool.lang.alsoOnTrue
import org.shypl.tool.logging.Logging
import org.shypl.tool.logging.ownLogger
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.fatal
import org.shypl.tool.utils.markFatalErrorReported
import org.shypl.tool.utils.assistant.Assistant
import org.shypl.tool.utils.collections.ArrayQueue

/**
 * Runs tasks one at a time, in the order they were passed, on top of an [Assistant].
 *
 * - While the worker is working, every passed task is queued. Each next task is run by a separate [Assistant.execute],
 *   so the worker never monopolizes a pool thread. When a task (or a capture) ends with an empty queue, the work ends
 *   right away, without involving the assistant.
 * - [execute] runs the task right inside the call only if the worker is not working, otherwise queues it.
 *   [defer] always queues it.
 * - [capture] / [release] ([withCapture]) give the calling thread access without a task: only if the worker is not
 *   working, or is working on the calling thread.
 * - [access] runs the action inline only if the worker is working on the calling thread ([accessible]).
 * - A task is done when it returns: coroutines or other asynchronous work it starts are not tracked by the worker.
 *
 * All errors are routed to the [errorHandler]: uncaught errors of tasks and actions (an [InterruptedException] restores
 * the interrupt status; a [VirtualMachineError] except [StackOverflowError] is reported and rethrown, the worker state
 * is cleaned up and the next step is scheduled anyway), unbalanced [release] calls, and tasks discarded because
 * the [assistant] is stopped.
 *
 * Passing tasks to a worker whose [assistant] is stopped (or refuses code otherwise) is an error of the application, so
 * the worker has no special state for it. When [Assistant.execute] refuses the next step, the error is reported, the queued tasks are discarded
 * ([suspendExecute] fails with an [IllegalStateException]) and the worker stops working. Later calls behave as usual:
 * [execute] on a not working worker still runs the task inside the call, and every refused next step is reported again.
 * Since the assistant is involved only when the queue is not empty, a stop is not noticed until a task is queued.
 * A stop that happens after the next step was accepted by the assistant is not detected: the worker stays [working] forever.
 */
open class Worker(
	private val assistant: Assistant,
	private val errorHandler: ErrorHandler,
) {
	private val lock = Any()
	private val queue = ArrayQueue<() -> Unit>()
	private val nextTaskFn = ::nextTask
	
	private var errorHandling = false
	@Volatile private var workingThread: Long = -1
	@Volatile private var _working = false
	@Volatile private var _relaxed = true
	private var taskRunning = false
	private var holds = 0
	
	val working: Boolean
		get() = _working
	
	/**
	 * `true` if the worker is working on the calling thread.
	 */
	val accessible: Boolean
		get() = workingThread == defineCurrentThread()
	
	/**
	 * `true` if the worker is not working, or the queue was empty when the current task started.
	 */
	val relaxed: Boolean
		get() = _relaxed
	
	fun execute(task: () -> Unit) {
		synchronized(lock) {
			if (_working) {
				_relaxed = false
				queue.add(task)
				return
			}
			startWork()
		}
		work(task)
	}
	
	fun defer(task: () -> Unit) {
		synchronized(lock) {
			_relaxed = false
			queue.add(task)
			if (_working) {
				return
			}
			startWork()
		}
		scheduleNextTask()
	}
	
	fun capture(): Boolean {
		synchronized(lock) {
			if (_working) {
				if (accessible) {
					holds++
					return true
				}
				return false
			}
			startWork()
			holds = 1
			assignWorkingThread()
		}
		return true
	}
	
	fun release() {
		val error = synchronized(lock) {
			when {
				!_working -> "Worker is not working"
				!accessible -> "Worker release on not owning thread"
				holds == 0 -> "Worker excess release"
				--holds > 0 -> return
				taskRunning -> return
				else -> {
					loseWorkingThread()
					null
				}
			}
		}
		if (error == null) {
			scheduleNextTask()
		}
		else {
			// Reported outside the lock: the handler may use this worker or wait for a thread that does
			errorHandler.handleErrorFullSafety(error)
		}
	}
	
	inline fun withCapture(action: () -> Unit): Boolean {
		if (capture()) {
			try {
				runTask(action)
			}
			finally {
				release()
			}
			return true
		}
		return false
	}
	
	inline fun access(action: () -> Unit): Boolean {
		return accessible.alsoOnTrue {
			runTask(action)
		}
	}
	
	inline fun accessOrExecute(crossinline action: () -> Unit) {
		access(action).alsoOnFalse {
			execute { action() }
		}
	}
	
	inline fun accessOrDefer(crossinline action: () -> Unit) {
		access(action).alsoOnFalse {
			defer { action() }
		}
	}
	
	/**
	 * Executes the [task] as [execute] does and returns its result, or throws its error.
	 *
	 * Cancellation of the coroutine skips the task if it has not started yet. If the task is discarded because
	 * the assistant refused the next step, an [IllegalStateException] is thrown.
	 *
	 * Errors of the [task] are thrown to the coroutine only, except a [VirtualMachineError] (but [StackOverflowError]),
	 * which is also reported to the error handler and rethrown, as for any other task.
	 *
	 * The coroutine is resumed from inside the task, so with an unconfined dispatcher its continuation runs inside
	 * the worker. Blocking on the result inside a task of the same worker (e.g. `runBlocking`) is a deadlock.
	 */
	suspend inline fun <R> suspendExecute(crossinline task: () -> R): R {
		return suspendCancellableCoroutine { continuation ->
			execute(object : ContinuationTask<R>(continuation) {
				override fun run(): R = task()
			})
		}
	}
	
	
	@PublishedApi
	internal inline fun runTask(task: () -> Unit) {
		try {
			task()
		}
		catch (e: Throwable) {
			catchRunTaskError(e)
		}
	}
	
	/**
	 * Handles an uncaught [error] of a task or an action, as [runTask] does: reports it to the error handler
	 * (an [InterruptedException] restores the interrupt status) and rethrows it if it is a [VirtualMachineError]
	 * except [StackOverflowError].
	 */
	@PublishedApi
	internal fun catchRunTaskError(error: Throwable) {
		if (error is InterruptedException) {
			Thread.currentThread().interrupt()
		}
		
		val nested: Boolean
		synchronized(lock) {
			nested = errorHandling
			errorHandling = true
		}
		
		if (nested) {
			// The error handler itself got here through this worker, reporting to it again may loop forever
			try {
				Logging.ownLogger().error("Worker run task uncaught error while handling another one", error)
			}
			catch (_: Throwable) {
				System.err.println(
					"Worker run task uncaught error while handling another one\n"
						+ error.stackTraceToString().prependIndent(" ") + "\n"
				)
			}
		}
		else if (!error.fatal || markFatalErrorReported(error)) {
			errorHandler.handleErrorFullSafety("Worker run task uncaught error", error)
		}
		
		synchronized(lock) {
			errorHandling = false
		}
		
		if (error.fatal) {
			throw error
		}
	}
	
	private fun startWork() {
		_working = true
	}
	
	private fun endWork() {
		_working = false
	}
	
	private fun work(task: () -> Unit) {
		synchronized(lock) {
			taskRunning = true
			assignWorkingThread()
		}
		try {
			runTask(task)
		}
		finally {
			val unreleased: Boolean
			synchronized(lock) {
				taskRunning = false
				unreleased = holds != 0
				holds = 0
				loseWorkingThread()
			}
			if (unreleased) {
				errorHandler.handleErrorFullSafety("Worker unreleased capture on task completion")
			}
			scheduleNextTask()
		}
	}
	
	private fun scheduleNextTask() {
		synchronized(lock) {
			if (queue.isEmpty()) {
				// Nothing to run, end the work right away instead of a separate step
				endWork()
				_relaxed = true
				return
			}
		}
		val success = assistant.execute(nextTaskFn)
		if (!success) {
			// Only the current state is known, not the cause of the refusal
			discardQueue(if (assistant.stopped) "next step refused by assistant, it is stopped" else "next step refused by assistant")
		}
	}
	
	private fun nextTask() {
		val task: () -> Unit
		synchronized(lock) {
			queue.poll().also {
				if (it == null) {
					endWork()
					_relaxed = true
					return
				}
				task = it
			}
			_relaxed = queue.isEmpty()
		}
		work(task)
	}
	
	private fun discardQueue(reason: String) {
		val tasks: List<() -> Unit>
		synchronized(lock) {
			endWork()
			_relaxed = true
			tasks = queue.toList()
			queue.clear()
		}
		errorHandler.handleErrorFullSafety("Worker $reason, ${tasks.size} queued tasks discarded")
		tasks.forEach { (it as? ContinuationTask<*>)?.discard(reason) }
	}
	
	private fun defineCurrentThread(): Long {
		return Thread.currentThread().threadId()
	}
	
	private fun assignWorkingThread() {
		workingThread = defineCurrentThread()
	}
	
	private fun loseWorkingThread() {
		workingThread = -1
	}
}

