package org.shypl.tool.utils.keeper

/**
 * Entity cache by id: an entity is loaded on first access and flushed (saved and freed) some time after it is
 * no longer used. A hold is an object ([Lease]), so a hold of another entity can't be released and a double
 * release doesn't pass unnoticed.
 *
 * Entities are changed only through leases ([M]); [get] / [touch] give read-only access ([E]).
 * A change is committed by releasing the lease ([Lease.release]) or explicitly ([Lease.commit]): the keeper saves
 * an entity only if a change of it was committed since its last save.
 */
interface Keeper<I : Any, E : Any, M : E> {
	/**
	 * Returns a lease of the entity, loading it if absent. The entity is not flushed until all its leases are released.
	 */
	fun hold(id: I): Lease<M>

	/**
	 * Like [hold], but only if the entity is already loaded: returns `null` instead of loading it.
	 */
	fun touchHold(id: I): Lease<M>?

	/**
	 * Returns the entity for reading, loading it if absent. The entity is not pinned: it may be flushed right after.
	 */
	fun get(id: I): E

	/**
	 * Like [get], but only if the entity is already loaded: returns `null` instead of loading it.
	 */
	fun touch(id: I): E?
}

/**
 * A hold of an entity of [Keeper]. [release] (or [close]) must be called exactly once.
 */
interface Lease<out M : Any> : AutoCloseable {
	/**
	 * @throws IllegalStateException if the lease is released
	 */
	val entity: M

	/**
	 * Commits the changes made under the lease so far, keeping the hold: the next save of the entity includes them.
	 * Useful for a long hold that changes the entity (e.g. a player session).
	 *
	 * @throws IllegalStateException if the lease is released
	 */
	fun commit()

	/**
	 * Releases the hold and commits the changes made under it.
	 *
	 * @throws IllegalStateException if the lease is already released
	 */
	fun release()

	/**
	 * Same as [release].
	 */
	override fun close() {
		release()
	}
}

/**
 * Runs [block] with the held entity and releases it, see [Keeper.hold].
 */
inline fun <I : Any, E : Any, M : E, R> Keeper<I, E, M>.capture(id: I, block: (M) -> R): R {
	return hold(id).use { block(it.entity) }
}

/**
 * Runs [block] with the held entity only if it is already loaded, see [Keeper.touchHold].
 *
 * @return `true` if the entity was loaded and [block] was run
 */
inline fun <I : Any, E : Any, M : E> Keeper<I, E, M>.touchCapture(id: I, block: (M) -> Unit): Boolean {
	val lease = touchHold(id) ?: return false
	lease.use { block(it.entity) }
	return true
}
