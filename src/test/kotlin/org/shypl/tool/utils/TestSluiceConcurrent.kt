package org.shypl.tool.utils

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertTrue

class TestSluiceConcurrent {
	@Test
	fun testConcurrency() {
		val sluice = Sluice(opened = true)
		val threads = 10
		val iterations = 10000
		val executor = Executors.newFixedThreadPool(threads + 2)
		val counter = AtomicInteger(0)
		val latch = CountDownLatch(threads)
		
		try {
			// Thread that keeps opening/closing
			executor.execute {
				while (!Thread.interrupted()) {
					sluice.open()
					Thread.yield()
					sluice.close()
					Thread.yield()
				}
			}
			
			// Threads that try to pass
			repeat(threads) {
				executor.execute {
					repeat(iterations) {
						sluice.pass {
							counter.incrementAndGet()
						}
					}
					latch.countDown()
				}
			}
			
			assertTrue(latch.await(10, TimeUnit.SECONDS))
			
			// Open it and check one more time
			sluice.open()
			sluice.pass { counter.incrementAndGet() }
			
			// Just ensure it didn't crash and some tasks actually passed (or not, if it was closed most of the time)
			// The main thing is to check for deadlocks or exceptions
		}
		finally {
			executor.shutdownNow()
		}
	}
}
