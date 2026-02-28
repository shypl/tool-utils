package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestMapMutableKeyedSet {

    data class Element(val id: Int, val name: String)

    @Test
    fun testRemove() {
        val set = mutableKeyedSetOf(Element::id)
        val e1 = Element(1, "A")
        val e2 = Element(1, "B")

        set.add(e1)
        assertTrue(set.contains(e1))
        assertFalse(set.contains(e2))

        // Пытаемся удалить e2, у которого такой же id как у e1, но само значение другое
        // В текущей (ошибочной) реализации это должно вернуть true и удалить e1
        val removed = set.remove(e2)
        
        // Ожидаемое поведение: e2 не должно быть удалено, так как его нет в сете, и e1 должно остаться
        assertFalse(removed, "Should not remove e2 because it's not in the set")
        assertTrue(set.contains(e1), "e1 should still be in the set")
        assertEquals(1, set.size, "Set size should still be 1")
    }
}
