package org.shypl.tool.utils.pool

import kotlin.test.Test
import kotlin.test.assertEquals

class TestAbstractObjectPool {
    @Test
    fun testAbstractMethods() {
        val allocator = object : ObjectAllocator<String> {
            var produced = 0
            var cleared = 0
            var disposed = 0
            override fun produceInstance() = "item" + (++produced)
            override fun clearInstance(instance: String) { cleared++ }
            override fun disposeInstance(instance: String) { disposed++ }
        }

        val pool = object : AbstractObjectPool<String>(allocator) {
            override fun take(): String = produceInstance()
            override fun back(instance: String) = clearInstance(instance)
            override fun clear() {
                disposeInstance("manual")
            }
        }

        assertEquals("item1", pool.take())
        pool.back("item1")
        assertEquals(1, allocator.produced)
        assertEquals(1, allocator.cleared)
        pool.clear()
        assertEquals(1, allocator.disposed)
    }
}
