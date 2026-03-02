package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TestPrimitiveArrayList {
	@Test
	fun testBooleanArrayList() {
		val list = BooleanArrayList(booleanArrayOf(true, false))
		assertEquals(2, list.size)
		assertTrue(list.contains(true))
		assertEquals(1, list.indexOf(false))
		assertEquals(1, list.lastIndexOf(false))
		assertEquals(true, list[0])
		assertEquals(true, list.set(0, false))
		assertEquals(false, list[0])
		assertEquals(2, list.iterator().asSequence().count())
		assertEquals(false, list.getSourceArray<BooleanArray>()[0])
		assertFailsWith<IndexOutOfBoundsException> { list[3] }
	}
	
	@Test
	fun testByteArrayList() {
		val list = ByteArrayList(byteArrayOf(1, 2))
		assertEquals(2, list.size)
		assertTrue(list.contains(1))
		assertEquals(1, list.indexOf(2))
		assertEquals(1, list.lastIndexOf(2))
		assertEquals(1, list[0])
		assertEquals(1, list.set(0, 3))
		assertEquals(3, list[0])
		assertEquals(2, list.iterator().asSequence().count())
		assertEquals(3, list.getSourceArray<ByteArray>()[0])
		assertFailsWith<IndexOutOfBoundsException> { list[3] }
	}
	
	@Test
	fun testDoubleArrayList() {
		val list = DoubleArrayList(doubleArrayOf(1.0, 2.0))
		assertEquals(2, list.size)
		assertTrue(list.contains(1.0))
		assertEquals(1, list.indexOf(2.0))
		assertEquals(1, list.lastIndexOf(2.0))
		assertEquals(1.0, list[0])
		assertEquals(1.0, list.set(0, 3.0))
		assertEquals(3.0, list[0])
		assertEquals(2, list.iterator().asSequence().count())
		assertEquals(3.0, list.getSourceArray<DoubleArray>()[0])
		assertFailsWith<IndexOutOfBoundsException> { list[3] }
	}
	
	@Test
	fun testIntArrayList() {
		val list = IntArrayList(intArrayOf(1, 2))
		assertEquals(2, list.size)
		assertTrue(list.contains(1))
		assertEquals(1, list.indexOf(2))
		assertEquals(1, list.lastIndexOf(2))
		assertEquals(1, list[0])
		assertEquals(1, list.set(0, 3))
		assertEquals(3, list[0])
		assertEquals(2, list.iterator().asSequence().count())
		assertEquals(3, list.getSourceArray<IntArray>()[0])
		assertFailsWith<IndexOutOfBoundsException> { list[3] }
	}
	
	@Test
	fun testLongArrayList() {
		val list = LongArrayList(longArrayOf(1, 2))
		assertEquals(2, list.size)
		assertTrue(list.contains(1))
		assertEquals(1, list.indexOf(2))
		assertEquals(1, list.lastIndexOf(2))
		assertEquals(1, list[0])
		assertEquals(1, list.set(0, 3))
		assertEquals(3, list[0])
		assertEquals(2, list.iterator().asSequence().count())
		assertEquals(3, list.getSourceArray<LongArray>()[0])
		assertFailsWith<IndexOutOfBoundsException> { list[3] }
	}
	@Test
	fun testSizeConstructors() {
		assertEquals(5, BooleanArrayList(5).size)
		assertEquals(5, ByteArrayList(5).size)
		assertEquals(5, DoubleArrayList(5).size)
		assertEquals(5, IntArrayList(5).size)
		assertEquals(5, LongArrayList(5).size)
	}
}
