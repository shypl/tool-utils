package org.shypl.tool.utils.assistant

import java.util.concurrent.Future

/**
 * An accepted [AssistantTask] backed by a [Future]: [cancel] cancels the [Future] once, without interrupting
 * the code if it is already running.
 */
class FutureAssistantTask(
	target: Future<*>,
) : AssistantTask {
	
	override val scheduled: Boolean
		get() = true
	
	private var target: Future<*>? = target
	
	override fun cancel() {
		synchronized(this) {
			val t = target
			if (t != null) {
				target = null
				t
			}
			else null
		}?.cancel(false)
	}
}