package org.shypl.tool.utils.operation

import org.shypl.tool.utils.Cancelable

/**
 * Action without arguments that can be invoked and canceled. Errors of the action propagate to the caller.
 *
 * [Operation1], [Operation2], [Operation3] are the same for 1, 2, 3 arguments.
 */
interface Operation0 : Cancelable {
	operator fun invoke()

	fun invokeAndCancel()
}

interface Operation1<in A> : Cancelable {
	operator fun invoke(a: A)

	fun invokeAndCancel(a: A)
}

interface Operation2<in A, in B> : Cancelable {
	operator fun invoke(a: A, b: B)

	fun invokeAndCancel(a: A, b: B)
}

interface Operation3<in A, in B, in C> : Cancelable {
	operator fun invoke(a: A, b: B, c: C)

	fun invokeAndCancel(a: A, b: B, c: C)
}
