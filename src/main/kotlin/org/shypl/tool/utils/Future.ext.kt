package org.shypl.tool.utils

import java.io.Closeable
import java.util.concurrent.Future

fun Future<*>.asCancelable(): Cancelable {
	return FutureInterrupter(this)
}

fun Future<*>.asClosable(): Closeable {
	return FutureInterrupter(this)
}

class FutureInterrupter(
	target: Future<*>,
) : Cancelable, Closeable {
	
	private var target: Future<*>? = target
	
	private fun interrupt() {
		synchronized(this) {
			val t = target
			if (t != null) {
				target = null
				t
			}
			else null
		}?.cancel(false)
	}
	
	override fun cancel() {
		interrupt()
	}
	
	override fun close() {
		interrupt()
	}
}