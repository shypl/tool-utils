package org.shypl.tool.utils

import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

fun ExecutorService.shutdownGracefully(timeout: Duration): Boolean {
	shutdown()
	try {
		if (!awaitTermination(timeout.inWholeNanoseconds, TimeUnit.NANOSECONDS)) {
			shutdownNow()
			
			if (!awaitTermination(timeout.inWholeNanoseconds, TimeUnit.NANOSECONDS)) {
				return false
			}
		}
	}
	catch (_: InterruptedException) {
		shutdownNow()
		Thread.currentThread().interrupt()
	}
	return true
}