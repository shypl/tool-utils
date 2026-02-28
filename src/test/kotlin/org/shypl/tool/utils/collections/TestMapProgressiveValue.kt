package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertFailsWith

class TestMapProgressiveValue {

    @Test
    fun testEmptyMap() {
        assertFailsWith<IllegalArgumentException> {
            MapProgressiveValue<Int, String>(emptyMap())
        }
    }
}
