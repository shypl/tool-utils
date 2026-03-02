package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TestKeyedSet {
    data class Element(val id: Int, val name: String)

    @Test
    fun testEmptyKeyedSet() {
        val set = emptyKeyedSet<Int, Element>()
        assertTrue(set.isEmpty())
        assertEquals(0, set.size)
        assertFalse(set.containsKey(1))
        assertNull(set.get(1))
        assertFalse(set.iterator().hasNext())
        assertTrue(set.containsAll(listOf()))
        assertFalse(set.containsAll(listOf(Element(1, "A"))))
    }

    @Test
    fun testKeyedSetOf() {
        val set = keyedSetOf(Element::id, Element(1, "A"), Element(2, "B"))
        assertEquals(2, set.size)
        assertEquals("A", set.get(1)?.name)
        assertTrue(set.containsKey(2))
        assertFalse(set.containsKey(3))
    }

    @Test
    fun testMutableKeyedSetOf() {
        val set = mutableKeyedSetOf(Element::id, Element(1, "A"))
        set.add(Element(2, "B"))
        assertEquals(2, set.size)
        set.removeKey(1)
        assertEquals(1, set.size)
        assertFalse(set.containsKey(1))
    }

    @Test
    fun testToKeySet() {
        val list = listOf(Element(1, "A"), Element(2, "B"))
        val set = list.toKeySet(Element::id)
        assertEquals(2, set.size)
        assertTrue(set.containsKey(1))

        val array = arrayOf(Element(3, "C"))
        val set2 = array.toKeySet(Element::id)
        assertEquals(1, set2.size)
    }

    @Test
    fun testToMutableKeySet() {
        val list = listOf(Element(1, "A"))
        val set = list.toMutableKeySet(Element::id)
        set.add(Element(2, "B"))
        assertEquals(2, set.size)

        val array = arrayOf(Element(3, "C"))
        val set2 = array.toMutableKeySet(Element::id)
        set2.add(Element(4, "D"))
        assertEquals(2, set2.size)
    }

    @Test
    fun testGetOrAdd() {
        val set = mutableKeyedSetOf(Element::id)
        val e1 = set.getOrAdd(1) { Element(it, "A") }
        assertEquals("A", e1.name)
        val e2 = set.getOrAdd(1) { Element(it, "B") }
        assertEquals("A", e2.name)
        assertEquals(1, set.size)
    }

    @Test
    fun testMapKeySet() {
        val set = keyedSetOf(Element::id, Element(1, "A"))
        val mapped = set.mapKeySet({ it.length }) { it.name }
        assertEquals(1, mapped.size)
        assertTrue(mapped.containsKey(1))
        assertEquals("A", mapped.get(1))
    }

    @Test
    fun testMapMutableKeySet() {
        val set = mutableKeyedSetOf(Element::id, Element(1, "A"))
        val mapped = set.mapMutableKeySet({ it.length }) { it.name }
        assertEquals(1, mapped.size)
        mapped.removeKey(1)
        assertEquals(0, mapped.size)
    }

    @Test
    fun testKeyedSetOperations() {
        val set = mutableKeyedSetOf(Element::id, Element(1, "A"), Element(2, "B"))
        
        assertTrue(set.contains(Element(1, "A")))
        assertFalse(set.contains(Element(1, "X")))
        
        assertTrue(set.containsAll(listOf(Element(1, "A"), Element(2, "B"))))
        
        set.clear()
        assertTrue(set.isEmpty())
        
        set.add(Element(3, "C"))
        val it = set.iterator()
        assertTrue(it.hasNext())
        assertEquals(3, it.next().id)
        it.remove()
        assertTrue(set.isEmpty())
    }

    @Test
    fun testRetainAll() {
        val set = mutableKeyedSetOf(Element::id, Element(1, "A"), Element(2, "B"), Element(3, "C"))
        val changed = set.retainAll(listOf(Element(1, "A"), Element(3, "X")))
        assertTrue(changed)
        assertEquals(1, set.size)
        assertTrue(set.containsKey(1))
        assertFalse(set.containsKey(3))
        assertFalse(set.containsKey(2))
    }
}
