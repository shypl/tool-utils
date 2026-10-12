package org.shypl.tool.utils

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TestSluiceConcurrent {
	@Test
	fun testConcurrency() {
		val sluice = Sluice(opened = true)
		val threads = 10
		val iterations = 10000
		val executor = Executors.newFixedThreadPool(threads + 2)
		val counter = AtomicInteger(0)
		val closedPasses = AtomicInteger(0)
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
							// close() waits for passes in progress: the sluice can't be closed during one
							if (!sluice.opened) closedPasses.incrementAndGet()
							counter.incrementAndGet()
						}
					}
					latch.countDown()
				}
			}
			
			assertTrue(latch.await(10, TimeUnit.SECONDS))
			
			assertEquals(0, closedPasses.get(), "No pass runs while the sluice is closed")
		}
		finally {
			executor.shutdownNow()
		}
	}
}
