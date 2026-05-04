package org.shypl.tool.utils.worker

import org.shypl.tool.lang.alsoOnFalse
import org.shypl.tool.lang.alsoOnTrue
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.Assistant
import org.shypl.tool.utils.collections.ArrayQueue
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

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
	
	val accessible: Boolean
		get() = workingThread == defineCurrentThread()
	
	val relaxed: Boolean
		get() = _relaxed
	
	private fun startWork() {
		_working = true
//		ownLogger.trace { "[${hashCode()}] Start work on thread ${defineCurrentThread()}" }
	}
	
	private fun endWork() {
		_working = false
//		ownLogger.trace { "[${hashCode()}] End work on thread ${defineCurrentThread()}" }
	}
	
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
//				ownLogger.trace { "[${hashCode()}] Capture failed on thread $workingThread != ${defineCurrentThread()}" }
				return false
			}
			startWork()
			holds = 1
			assignWorkingThread()
		}
		return true
	}
	
	fun release() {
		synchronized(lock) {
			if (!_working || !accessible) {
				return
			}
			
			if (holds > 0) {
				if (--holds > 0 || taskRunning) {
					return
				}
			}
			else {
				errorHandler.handleErrorFullSafety("Worker excess release")
				return
			}
			loseWorkingThread()
		}
		scheduleNextTask()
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
	
	fun catchRunTaskError(error: Throwable) {
		synchronized(lock) {
			if (errorHandling) {
				throw IllegalStateException("Worker run task uncaught error already handled", error)
			}
			errorHandling = true
		}
		errorHandler.handleErrorFullSafety("Worker run task uncaught error", error)
		synchronized(lock) {
			errorHandling = false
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
	
	suspend inline fun <R> suspendExecute(crossinline task: () -> R): R {
		return suspendCoroutine { continuation ->
			execute {
				try {
					continuation.resume(task())
				}
				catch (e: Throwable) {
					continuation.resumeWithException(e)
				}
			}
		}
	}
	
	
	private fun work(task: () -> Unit) {
		synchronized(lock) {
			holds = 1
			taskRunning = true
			assignWorkingThread()
		}
		runTask(task)
		synchronized(lock) {
			taskRunning = false
			if (holds > 1) {
				errorHandler.handleErrorFullSafety("Worker unreleased capture on task completion")
			}
			holds = 0
			loseWorkingThread()
		}
		scheduleNextTask()
	}
	
	private fun scheduleNextTask() {
		assistant.execute(nextTaskFn)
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
	
	private fun defineCurrentThread(): Long {
		return Thread.currentThread().threadId()
	}
	
	private fun assignWorkingThread() {
		workingThread = defineCurrentThread()
//		ownLogger.trace { "[${hashCode()}] Assign working thread $workingThread" }
	}
	
	private fun loseWorkingThread() {
//		ownLogger.trace { "[${hashCode()}] Lose working thread $workingThread" }
		workingThread = -1
	}
}