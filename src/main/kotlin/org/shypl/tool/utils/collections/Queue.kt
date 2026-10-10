package org.shypl.tool.utils.collections

interface Queue<E : Any> : List<E> {
	fun add(element: E): Boolean
	
	fun poll(): E?
	
	fun clear()
}