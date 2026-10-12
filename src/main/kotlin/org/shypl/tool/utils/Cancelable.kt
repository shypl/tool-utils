package org.shypl.tool.utils

fun interface Cancelable {
	fun cancel()
	
	companion object {
		@JvmStatic
		val DUMMY = Cancelable { }
	}
}