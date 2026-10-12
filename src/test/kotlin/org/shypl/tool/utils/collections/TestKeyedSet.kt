package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertFailsWith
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
        
        assertFailsWith<IllegalArgumentException> { set.getOrAdd(2) { Element(1, "C") } }
        assertEquals("A", set[1]?.name, "The set stays unchanged")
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
        assertTrue(set.contains(Element(1, "X")))
        assertFalse(set.contains(Element(3, "A")))
        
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
        assertEquals(2, set.size)
        assertTrue(set.containsKey(1))
        assertTrue(set.containsKey(3))
        assertFalse(set.containsKey(2))
        assertFalse(set.retainAll(listOf(Element(1, "Y"), Element(3, "Z"))))
    }

    @Test
    fun testEqualsHashCodeToString() {
        val set = keyedSetOf(Element::id, Element(1, "A"), Element(2, "B"))
        val plain = setOf(Element(1, "A"), Element(2, "B"))

        assertEquals(plain, set)
        assertEquals(set, plain)
        assertEquals(plain.hashCode(), set.hashCode())
        assertEquals(set, mutableKeyedSetOf(Element::id, Element(2, "B"), Element(1, "A")))
        assertFalse(set == setOf(Element(1, "A"), Element(2, "X")))
        assertFalse(set.equals(setOf("A", "B")))
        assertEquals(plain.toString().length, set.toString().length)
        assertTrue(set.toString().startsWith("[Element("))
    }

    @Test
    fun testEmptyKeyedSetEquality() {
        assertEquals(emptySet<Element>(), emptyKeyedSet<Int, Element>())
        assertEquals(emptyKeyedSet<Int, Element>(), emptySet<Element>())
        assertEquals(0, emptyKeyedSet<Int, Element>().hashCode())
        assertEquals("[]", emptyKeyedSet<Int, Element>().toString())
        assertEquals(emptyKeyedSet<Int, Element>(), mutableKeyedSetOf(Element::id))
    }

    @Test
    fun testContainsAllUsesKeyLookup() {
        val set = mutableKeyedSetOf(Element::id, Element(1, "A"))

        assertTrue(set.containsAll(listOf(Element(1, "X"))))
        assertTrue(set.containsAll(listOf(Element(1, "A"))))
        assertFalse(set.containsAll(listOf(Element(1, "A"), Element(2, "A"))))

        val big = (0 until 100_000).map { it }.toMutableKeySet { it }
        assertTrue(big.containsAll((0 until 100_000).toList()))
    }

    @Test
    fun testEqualsComparesElementsNotKeys() {
        val a = keyedSetOf(Element::id, Element(1, "A"))
        val b = mutableKeyedSetOf(Element::id, Element(1, "X"))

        assertNotEquals<Set<Element>>(a, b)
        assertNotEquals<Set<Element>>(b, a)
        assertNotEquals<Set<Element>>(a, setOf(Element(1, "X")))
    }

    @Test
    fun testAddReplacesByKey() {
        val set = mutableKeyedSetOf(Element::id)

        assertTrue(set.add(Element(1, "A")))
        assertFalse(set.add(Element(1, "A")))
        assertTrue(set.add(Element(1, "B")))
        assertEquals(Element(1, "B"), set[1])
        assertEquals(1, set.size)
    }

    @Test
    fun testMapKeyedSetIsReadOnly() {
        val set = keyedSetOf(Element::id, Element(1, "A"))

        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> { (set.keys as MutableSet<Int>).remove(1) }
        assertFailsWith<UnsupportedOperationException> { (set.iterator() as MutableIterator<Element>).apply { next() }.remove() }
        assertEquals(1, set.size)
    }

    @Test
    fun testConstructorValidatesKeys() {
        assertFailsWith<IllegalArgumentException> { MapKeyedSet(Element::id, mapOf(2 to Element(1, "A"))) }
        assertFailsWith<IllegalArgumentException> { MapMutableKeyedSet(Element::id, hashMapOf(2 to Element(1, "A"))) }
        assertEquals(1, MapKeyedSet(Element::id, mapOf(1 to Element(1, "A"))).size)
        assertEquals(1, MapMutableKeyedSet(Element::id, hashMapOf(1 to Element(1, "A"))).size)
    }

    @Test
    fun testOnlyValidatingConstructorsArePublic() {
        val expected = listOf(listOf(Function1::class.java, Map::class.java))
        for (type in listOf(MapKeyedSet::class.java, MapMutableKeyedSet::class.java)) {
            val publicConstructors = type.constructors.filter { !it.isSynthetic }.map { it.parameterTypes.toList() }
            assertEquals(expected, publicConstructors, type.simpleName)
        }
    }
}
