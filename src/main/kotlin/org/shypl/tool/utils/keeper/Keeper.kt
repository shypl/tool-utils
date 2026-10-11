package org.shypl.tool.utils.keeper

/**
 * Entity cache by id. A loaded entity is flushed (saved and freed) after some idle time unless it is held.
 */
interface Keeper<I : Any, E : Any, M : E> {
	/**
	 * Returns the entity, loading it if absent, and pins it: it is not flushed until the matching [release].
	 * Each hold needs exactly one [release].
	 */
	fun hold(id: I): M
	
	/**
	 * Like [hold], but only if the entity is already loaded: returns `null` instead of loading it.
	 */
	fun touchHold(id: I): M?
	
	/**
	 * Releases one [hold] / [touchHold].
	 *
	 * @throws IllegalStateException if the entity is not held
	 */
	fun release(id: I)
	
	/**
	 * Returns the entity, loading it if absent, and postpones its flush. The entity is not pinned: changes made
	 * through it after the flush starts may be lost; use [hold] / [capture] to change it.
	 */
	fun get(id: I): E
	
	/**
	 * Like [get], but only if the entity is already loaded: returns `null` instead of loading it.
	 */
	fun touch(id: I): E?
}

/**
 * Runs [block] with the held entity, see [Keeper.hold].
 */
inline fun <I : Any, E : Any, M : E, R> Keeper<I, E, M>.capture(id: I, block: (M) -> R): R {
	return holding(id, hold(id), block)
}

/**
 * Runs [block] with the held entity only if it is already loaded, see [Keeper.touchHold].
 */
inline fun <I : Any, E : Any, M : E> Keeper<I, E, M>.touchCapture(id: I, block: (M) -> Unit) {
	holding(id, touchHold(id) ?: return, block)
}

/**
 * Runs [block] with the held [entity] and releases it. A release error doesn't hide an error of the [block].
 */
@PublishedApi
internal inline fun <I : Any, E : Any, M : E, R> Keeper<I, E, M>.holding(id: I, entity: M, block: (M) -> R): R {
	val result = try {
		block(entity)
	}
	catch (e: Throwable) {
		try {
			release(id)
		}
		catch (r: Throwable) {
			e.addSuppressed(r)
		}
		throw e
	}
	release(id)
	return result
}
