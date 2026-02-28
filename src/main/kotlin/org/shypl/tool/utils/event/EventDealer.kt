package org.shypl.tool.utils.event

import org.shypl.tool.utils.Cancelable
import kotlin.reflect.KClass

interface EventDealer<E : Any> {
	fun <T : E> observeEvent(type: KClass<T>, fn: (T) -> Unit): Cancelable
}

inline fun <reified T : Any> EventDealer<in T>.observeEvent(noinline fn: (T) -> Unit): Cancelable {
	return observeEvent(T::class, fn)
}