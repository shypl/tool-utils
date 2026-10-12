package org.shypl.tool.utils

/**
 * Calls [action] for every element even if some calls throw: the first error is rethrown after all calls,
 * the others are attached to it as suppressed.
 */
inline fun <T> List<T>.forEachSafely(action: (T) -> Unit) {
	var error: Throwable? = null
	for (element in this) {
		try {
			action(element)
		}
		catch (e: Throwable) {
			if (error == null) error = e else error.addSuppressed(e)
		}
	}
	if (error != null) {
		throw error
	}
}