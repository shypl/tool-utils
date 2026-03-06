package org.shypl.tool.utils

import java.util.concurrent.Future

fun Future<*>.asCancelable(): Cancelable {
	return CancelableFuture(this)
}

class CancelableFuture(
	feature: Future<*>,
) : Cancelable {
	
	@Volatile private var feature: Future<*>? = feature
	
	override fun cancel() {
		synchronized(this) {
			val f = feature
			if (f != null) {
				feature = null
				f.cancel(false)
			}
		}
	}
}