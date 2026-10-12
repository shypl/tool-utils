package org.shypl.tool.utils

fun interface Startable {
	fun start(): Stoppable?
	
	companion object {
		@JvmStatic
		val DUMMY = Startable { null }
	}
}