package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable

/**
 * Code passed to [Assistant.charge].
 */
interface AssistantTask : Cancelable {
	/**
	 * `true` if the code is accepted by the assistant, `false` if it is discarded ([DUMMY]).
	 */
	val scheduled: Boolean
	
	companion object {
		@JvmStatic
		val DUMMY = object : AssistantTask {
			override val scheduled = false
			override fun cancel() {}
		}
	}
}