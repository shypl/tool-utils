package org.shypl.tool.utils.operation

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import java.util.concurrent.atomic.AtomicReference

/**
 * Operation of a single action [F], invokable until canceled. [onCancel] is called once, on the first [cancel]
 * or `invokeAndCancel`.
 *
 * An error of the action goes to [catchError] (rethrows by default), after which the operation is canceled.
 *
 * Thread-safe; the action and the hooks are called outside any lock, an `invoke` concurrent with [cancel]
 * may still run the action.
 */
sealed class OperationAction<F : Function<Unit>>(action: F) : Cancelable {

	private val action = AtomicReference<F?>(action)

	internal inline fun invokeAction(call: (F) -> Unit) {
		val action = action.get() ?: return
		try {
			call(action)
		}
		catch (e: Throwable) {
			failInvoke(e)
		}
	}

	internal inline fun invokeActionAndCancel(call: (F) -> Unit) {
		val action = action.getAndSet(null) ?: return
		try {
			call(action)
		}
		catch (e: Throwable) {
			failInvokeAndCancel(e)
			return
		}
		onCancel()
	}

	override fun cancel() {
		if (action.getAndSet(null) != null) {
			onCancel()
		}
	}

	protected open fun onCancel() {}

	protected open fun catchError(error: Throwable) {
		throw error
	}

	internal fun failInvoke(error: Throwable) {
		try {
			catchError(error)
		}
		catch (e: Throwable) {
			ErrorHandler.rethrowAfter(e, ::cancel)
		}
		cancel()
	}

	internal fun failInvokeAndCancel(error: Throwable) {
		try {
			catchError(error)
		}
		catch (e: Throwable) {
			ErrorHandler.rethrowAfter(e, ::onCancel)
		}
		onCancel()
	}
}

open class OperationAction0(action: () -> Unit) : OperationAction<() -> Unit>(action), Operation0 {
	override fun invoke() = invokeAction { it() }

	override fun invokeAndCancel() = invokeActionAndCancel { it() }
}

open class OperationAction1<A>(action: (A) -> Unit) : OperationAction<(A) -> Unit>(action), Operation1<A> {
	override fun invoke(a: A) = invokeAction { it(a) }

	override fun invokeAndCancel(a: A) = invokeActionAndCancel { it(a) }
}

open class OperationAction2<A, B>(action: (A, B) -> Unit) : OperationAction<(A, B) -> Unit>(action), Operation2<A, B> {
	override fun invoke(a: A, b: B) = invokeAction { it(a, b) }

	override fun invokeAndCancel(a: A, b: B) = invokeActionAndCancel { it(a, b) }
}

open class OperationAction3<A, B, C>(action: (A, B, C) -> Unit) : OperationAction<(A, B, C) -> Unit>(action), Operation3<A, B, C> {
	override fun invoke(a: A, b: B, c: C) = invokeAction { it(a, b, c) }

	override fun invokeAndCancel(a: A, b: B, c: C) = invokeActionAndCancel { it(a, b, c) }
}

open class OperationAction4<A, B, C, D>(action: (A, B, C, D) -> Unit) : OperationAction<(A, B, C, D) -> Unit>(action), Operation4<A, B, C, D> {
	override fun invoke(a: A, b: B, c: C, d: D) = invokeAction { it(a, b, c, d) }

	override fun invokeAndCancel(a: A, b: B, c: C, d: D) = invokeActionAndCancel { it(a, b, c, d) }
}
