package org.shypl.tool.utils

fun interface Stoppable {
	fun stop()
	
	companion object {
		@JvmStatic
		val DUMMY = Stoppable { }
	}
}