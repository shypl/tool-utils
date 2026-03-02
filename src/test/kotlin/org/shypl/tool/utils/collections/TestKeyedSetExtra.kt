package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestKeyedSetExtra {
    data class Element(val id: Int, val name: String)

    @Test
    fun testIterableToKeySet() {
        val iterable: Iterable<Element> = listOf(Element(1, "A"), Element(2, "B"))
        val set = iterable.toKeySet(Element::id)
        assertEquals(2, set.size)
        assertTrue(set.containsKey(1))
        
        val mutableSet = iterable.toMutableKeySet(Element::id)
        assertEquals(2, mutableSet.size)
        mutableSet.add(Element(3, "C"))
        assertEquals(3, mutableSet.size)
    }

    @Test
    fun testKeyedSetOfEmpty() {
        val set = keyedSetOf(Element::id)
        assertTrue(set.isEmpty())
    }

    @Test
    fun testMapKeySetExtra() {
        val list = listOf(Element(1, "A"), Element(2, "B"))
        val iterable: Iterable<Element> = list
        val array = list.toTypedArray()

        // Iterable mapKeySet
        val s1 = iterable.mapKeySet({ it.id }) { it }
        assertEquals(2, s1.size)
        
        val s2 = iterable.mapMutableKeySet({ it.id }) { it }
        assertEquals(2, s2.size)

        // Array mapKeySet
        val s3 = array.mapKeySet({ it.id }) { it }
        assertEquals(2, s3.size)

        val s4 = array.mapMutableKeySet({ it.id }) { it }
        assertEquals(2, s4.size)
    }

    @Test
    fun testMutableKeyedSetOperations() {
        val set = mutableKeyedSetOf(Element::id)
        
        // add
        assertTrue(set.add(Element(1, "A")))
        assertFalse(set.add(Element(1, "A"))) // already exists with same value, but add in MapMutableKeyedSet returns true if map changed?
        // Let's check implementation of add
        /*
        override fun add(element: E): Boolean {
            return map.put(keyer(element), element) !== element
        }
        */
        // If we add same element, put returns old value which is same.
        
        assertTrue(set.add(Element(2, "B")))
        
        // addAll
        set.addAll(listOf(Element(3, "C"), Element(4, "D")))
        assertEquals(4, set.size)
        
        // removeAll
        set.removeAll(listOf(Element(1, "A"), Element(3, "C")))
        assertEquals(2, set.size)
        assertFalse(set.containsKey(1))
        assertFalse(set.containsKey(3))
        
        // getOrAdd extension
        val e5 = set.getOrAdd(5) { Element(it, "E") }
        assertEquals(5, e5.id)
        assertEquals(3, set.size)
    }

    @Test
    fun testEmptyKeyedSetContains() {
        val set = emptyKeyedSet<Int, Element>()
        assertFalse(set.contains(Element(1, "A")))
    }
}
