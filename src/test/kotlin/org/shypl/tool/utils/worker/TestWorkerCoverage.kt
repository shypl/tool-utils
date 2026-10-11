package org.shypl.tool.utils.worker

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.Assistant
import org.shypl.tool.utils.assistant.AssistantTask
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestWorkerCoverage {

    private class MockAssistant : Assistant {
        override val stopped = false
        val tasks = mutableListOf<() -> Unit>()
        override fun execute(code: () -> Unit): Boolean {
            tasks.add(code)
            return true
        }

        override fun charge(code: () -> Unit): AssistantTask {
            tasks.add(code)
            return AssistantTask.DUMMY
        }
        
        fun runAll() {
            while (tasks.isNotEmpty()) {
                tasks.removeAt(0).invoke()
            }
        }
    }

    private class MockErrorHandler : ErrorHandler {
        val errors = mutableListOf<String>()
        override fun handleError(message: String, error: Throwable?) {
            errors.add(message)
        }
    }

    @Test
    fun testWithCapture() {
        val assistant = MockAssistant()
        val worker = Worker(assistant, MockErrorHandler())
        val run = AtomicBoolean(false)
        
        worker.withCapture {
            run.set(true)
            assertTrue(worker.accessible)
        }
        
        assertTrue(run.get())
        assertEquals(1, assistant.tasks.size) // nextTask after release
        assistant.runAll()
        assertFalse(worker.working)
    }

    @Test
    fun testAccessMethods() {
        val assistant = MockAssistant()
        val worker = Worker(assistant, MockErrorHandler())
        val run = AtomicInteger(0)

        // access - not accessible
        assertFalse(worker.access { run.incrementAndGet() })
        
        // accessOrExecute - executes immediately if not working
        worker.accessOrExecute { run.incrementAndGet() }
        assertEquals(1, run.get())
        assertEquals(1, assistant.tasks.size) // nextTask
        assistant.runAll()

        // accessOrDefer - defers
        worker.accessOrDefer { run.incrementAndGet() }
        assertEquals(1, run.get()) // not yet
        assertEquals(1, assistant.tasks.size) // execute (task)
        assistant.runAll() // run task and nextTask
        assertEquals(2, run.get())

        // inside capture
        worker.withCapture {
            assertTrue(worker.access { run.incrementAndGet() })
            assertEquals(3, run.get())
            
            worker.accessOrExecute { run.incrementAndGet() }
            assertEquals(4, run.get())
            
            worker.accessOrDefer { run.incrementAndGet() }
            assertEquals(4, run.get()) // deferred
        }
        assistant.runAll()
        assertEquals(5, run.get())
    }

    @Test
    fun testSuspendExecute() {
        val assistant = MockAssistant()
        val worker = Worker(assistant, MockErrorHandler())
        val result = AtomicInteger(0)
        val latch = CountDownLatch(1)

        suspend {
            val res = worker.suspendExecute {
                42
            }
            result.set(res)
            latch.countDown()
        }.startCoroutine(object : Continuation<Unit> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<Unit>) {}
        })

        assistant.runAll()
        
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(42, result.get())
    }
    
    @Test
    fun testCatchRunTaskError() {
        val errorHandler = MockErrorHandler()
        val worker = Worker(MockAssistant(), errorHandler)
        val error = RuntimeException("test")
        worker.catchRunTaskError(error)
        assertEquals(1, errorHandler.errors.size)
        assertEquals("Worker run task uncaught error", errorHandler.errors[0])
    }
}
