package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.TemporalAssistant
import org.shypl.tool.utils.fatal
import org.shypl.tool.utils.handleCaughtError
import org.shypl.tool.utils.handleErrorFullSafety
import org.shypl.tool.utils.protect
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Entity cache: an entity is loaded on first access and flushed (saved and freed) after [lifetime] without access,
 * unless it is held.
 *
 * - [lifetime] — idle time after the last access before the flush; the flush is planned on [assistant].
 *   If [assistant] refuses to plan it (e.g. it is stopped), this is reported to [errorHandler] and the entity stays
 *   in memory until the next access or [flush].
 * - [loadLimit] — the longest time to wait for an entity being loaded or freed by another thread.
 *
 * [saveEntity] / [freeEntity] errors are reported to [errorHandler]: an entity that failed to save stays and is flushed
 * again after [lifetime], an entity that failed to free is removed anyway. [loadEntity] errors are thrown to the caller
 * and to all callers that waited for that load.
 *
 * [loadEntity], [saveEntity] and [freeEntity] are called without locks. A recursive access to an entity from its own
 * [loadEntity] or [freeEntity] throws an [IllegalStateException].
 */
abstract class AbstractKeeper<I : Any, E : Any>(
	private val assistant: TemporalAssistant,
	private val errorHandler: ErrorHandler,
	private val lifetime: Duration,
	private val loadLimit: Duration = 10.seconds,
) : Keeper<I, E, E> {
	
	private val entities = ConcurrentHashMap<I, Entry<E>>()
	
	init {
		require(!lifetime.isNegative()) { "Lifetime must not be negative" }
		require(!loadLimit.isNegative()) { "Load limit must not be negative" }
	}
	
	protected abstract fun loadEntity(id: I): E
	
	protected abstract fun saveEntity(id: I, entity: E)
	
	protected abstract fun freeEntity(id: I, entity: E)
	
	override fun touch(id: I): E? {
		return acquire(id, hold = false, load = false)
	}
	
	override fun touchHold(id: I): E? {
		return acquire(id, hold = true, load = false)
	}
	
	override fun get(id: I): E {
		return acquire(id, hold = false, load = true)!!
	}
	
	override fun hold(id: I): E {
		return acquire(id, hold = true, load = true)!!
	}
	
	final override fun release(id: I) {
		val entry = entities[id] ?: throw IllegalStateException("Entry[$id] does not exist")
		var drop = Cancelable.DUMMY
		var gen = NO_FLUSH
		
		synchronized(entry) {
			if (entry.holds == 0) {
				throw IllegalStateException(if (entry.alive) "Entry[$id] excess release" else "Entry[$id] does not exist")
			}
			entry.holds -= 1
			if (entry.state == EntryState.SAVING) {
				// changes made under the hold may be missed by the save in progress
				entry.restore = true
			}
			else if (entry.holds == 0) {
				drop = entry.dropFlush()
				gen = entry.flushGen
			}
		}
		
		planFlush(id, entry, drop, gen)
	}
	
	/**
	 * Saves all loaded entities and frees those that are not held. Held entities are saved concurrently with
	 * their holders and stay loaded. Entities being saved at the moment are skipped. Save errors are reported
	 * to the [errorHandler]. Doesn't prevent new loads.
	 *
	 * @return `true` if no entities are left
	 */
	fun flush(): Boolean {
		for ((id, entry) in entities) {
			val drop = synchronized(entry) {
				if (entry.state == EntryState.READY) entry.startSaving() else null
			}
			if (drop != null) {
				cancelFlush(id, drop)
				store(id, entry, free = true)
			}
		}
		return entities.isEmpty()
	}
	
	/**
	 * Saves all loaded entities, keeping them loaded. Held entities are saved too, concurrently with their holders.
	 * Entities being saved at the moment are skipped. Save errors are reported to the [errorHandler].
	 */
	fun save() {
		for ((id, entry) in entities) {
			val drop = synchronized(entry) {
				if (entry.state == EntryState.READY) entry.startSaving() else null
			}
			if (drop != null) {
				cancelFlush(id, drop)
				store(id, entry, free = false)
			}
		}
	}
	
	/**
	 * Calls [action] for each loaded entity, without accessing it (the flush is not postponed).
	 */
	fun forEach(action: (I, E) -> Unit) {
		for ((id, entry) in entities) {
			val entity = synchronized(entry) { if (entry.alive) entry.entity else null } ?: continue
			action(id, entity)
		}
	}
	
	/**
	 * Calls [action] for each loaded entity, without accessing it (the flush is not postponed).
	 */
	fun forEachEntity(action: (E) -> Unit) {
		forEach { _, entity -> action(entity) }
	}
	
	/**
	 * Returns the entity and postpones its flush, or pins it if [hold].
	 * If the entity is absent, loads it if [load], otherwise returns `null`.
	 */
	private fun acquire(id: I, hold: Boolean, load: Boolean): E? {
		// the entry whose load was awaited: it is accessed again directly, so a failed load is not repeated
		var loaded: Entry<E>? = null
		
		while (true) {
			val entry = loaded ?: if (load) {
				var created = false
				val e = entities.computeIfAbsent(id) {
					created = true
					Entry(Thread.currentThread())
				}
				if (created) return performLoad(id, e, hold)
				e
			}
			else {
				entities[id] ?: return null
			}
			loaded = null
			
			var entity: E? = null
			var drop = Cancelable.DUMMY
			var gen = NO_FLUSH
			
			val latch = synchronized(entry) {
				when (entry.state) {
					EntryState.READY, EntryState.SAVING    -> {
						entity = entry.entity
						if (entry.state == EntryState.SAVING) {
							entry.restore = true
						}
						if (hold) {
							entry.holds += 1
							if (entry.holds == 1) drop = entry.dropFlush()
						}
						else if (entry.state == EntryState.READY && entry.holds == 0) {
							drop = entry.dropFlush()
							gen = entry.flushGen
						}
						null
					}
					
					EntryState.LOADING, EntryState.FREEING -> {
						if (!load) return null
						if (entry.owner === Thread.currentThread()) {
							throw IllegalStateException("Entry[$id] recursive access during ${entry.state.name.lowercase()}")
						}
						if (entry.state == EntryState.LOADING) entry.loadLatch else entry.freeLatch
					}
					
					EntryState.ABSENT                      -> {
						if (!load) return null
						throw IllegalStateException("Entry[$id] load failed", entry.loadError)
					}
				}
			}
			
			if (latch == null) {
				planFlush(id, entry, drop, gen)
				return entity
			}
			
			if (latch === entry.loadLatch) {
				awaitLatch(latch, id, "load")
				loaded = entry
			}
			else {
				awaitLatch(latch, id, "freeing")
			}
		}
	}
	
	private fun performLoad(id: I, entry: Entry<E>, hold: Boolean): E {
		val entity = try {
			loadEntity(id)
		}
		catch (e: Throwable) {
			synchronized(entry) {
				entry.state = EntryState.ABSENT
				entry.loadError = e
				entry.owner = null
			}
			entities.remove(id, entry)
			entry.loadLatch.countDown()
			if (e is InterruptedException) Thread.currentThread().interrupt()
			if (e.fatal) throw e
			throw IllegalStateException("Entry[$id] load failed", e)
		}
		
		var gen = NO_FLUSH
		synchronized(entry) {
			entry.entity = entity
			entry.state = EntryState.READY
			entry.owner = null
			if (hold) entry.holds = 1 else gen = entry.flushGen
		}
		entry.loadLatch.countDown()
		
		planFlush(id, entry, Cancelable.DUMMY, gen)
		return entity
	}
	
	private fun awaitLatch(latch: CountDownLatch, id: I, action: String) {
		val completed = try {
			latch.await(loadLimit.inWholeNanoseconds, TimeUnit.NANOSECONDS)
		}
		catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			throw IllegalStateException("Entry[$id] waiting for $action interrupted", e)
		}
		if (!completed) {
			throw IllegalStateException("Entry[$id] $action timeout")
		}
	}
	
	/**
	 * Cancels the [drop] flush task and plans a new one with generation [gen] (unless [NO_FLUSH]).
	 * Called outside the entry lock: the assistant may report to the [errorHandler].
	 */
	private fun planFlush(id: I, entry: Entry<E>, drop: Cancelable, gen: Long) {
		cancelFlush(id, drop)
		if (gen == NO_FLUSH) return
		
		val task = try {
			assistant.schedule(lifetime) { flushByTimer(id, entry, gen) }
		}
		catch (e: Throwable) {
			errorHandler.handleCaughtError("Entry[$id] flush planning failed", e)
			return
		}
		
		if (!task.scheduled) {
			errorHandler.handleErrorFullSafety("Entry[$id] flush is not planned: assistant refused it")
			return
		}
		
		synchronized(entry) {
			if (entry.flushGen == gen) {
				entry.flusher = task
				return
			}
		}
		// replanned or pinned concurrently
		task.cancel()
	}
	
	private fun cancelFlush(id: I, task: Cancelable) {
		if (task !== Cancelable.DUMMY) {
			errorHandler.protect({ "Entry[$id] flush cancel failed" }) { task.cancel() }
		}
	}
	
	private fun flushByTimer(id: I, entry: Entry<E>, gen: Long) {
		synchronized(entry) {
			if (entry.flushGen != gen || entry.state != EntryState.READY || entry.holds != 0) return
			entry.startSaving()
		}
		store(id, entry, free = true)
	}
	
	/**
	 * Saves the [entry] in the [EntryState.SAVING] state, then frees it if [free] and it was not accessed meanwhile,
	 * otherwise returns it to [EntryState.READY].
	 */
	private fun store(id: I, entry: Entry<E>, free: Boolean) {
		val entity = entry.entity
		
		val error = try {
			saveEntity(id, entity)
			null
		}
		catch (e: Throwable) {
			e
		}
		
		var drop = Cancelable.DUMMY
		var gen = NO_FLUSH
		val freeing = synchronized(entry) {
			if (free && error == null && entry.holds == 0 && !entry.restore) {
				entry.state = EntryState.FREEING
				entry.owner = Thread.currentThread()
				true
			}
			else {
				entry.state = EntryState.READY
				entry.restore = false
				if (entry.holds == 0) {
					drop = entry.dropFlush()
					gen = entry.flushGen
				}
				false
			}
		}
		
		// the entry is consistent before the error is reported: a fatal one is rethrown
		planFlush(id, entry, drop, gen)
		
		if (error != null) {
			errorHandler.handleCaughtError("Entry[$id] save failed", error)
		}
		
		if (freeing) {
			try {
				freeEntity(id, entity)
			}
			catch (e: Throwable) {
				errorHandler.handleCaughtError("Entry[$id] free failed", e)
			}
			finally {
				entities.remove(id, entry)
				entry.freeLatch.countDown()
			}
		}
	}
	
	private companion object {
		const val NO_FLUSH = -1L
	}
}

/**
 * All fields are guarded by the entry lock. An entry leaves the map only in the [EntryState.FREEING] or
 * [EntryState.ABSENT] state, so an entry found in another state under its lock is still in the map.
 */
private class Entry<E : Any>(
	/**
	 * The thread loading or freeing the entity, to fail a recursive access instead of waiting for itself.
	 */
	var owner: Thread?,
) {
	var state = EntryState.LOADING
	var holds = 0
	lateinit var entity: E
	var loadError: Throwable? = null
	
	/**
	 * Set by an access during [EntryState.SAVING]: the entity stays loaded after the save.
	 */
	var restore = false
	
	/**
	 * Generation of the planned flush: a flush task runs only if its generation is still current,
	 * so a task that started before its cancel does nothing.
	 */
	var flushGen = 0L
	var flusher = Cancelable.DUMMY
	
	val loadLatch = CountDownLatch(1)
	val freeLatch = CountDownLatch(1)
	
	val alive: Boolean
		get() = state == EntryState.READY || state == EntryState.SAVING
	
	/**
	 * Invalidates the planned flush. Returns its task to cancel outside the lock.
	 */
	fun dropFlush(): Cancelable {
		flushGen += 1
		return flusher.also { flusher = Cancelable.DUMMY }
	}
	
	/**
	 * Moves the [EntryState.READY] entry to [EntryState.SAVING]. Returns the planned flush task to cancel outside the lock.
	 */
	fun startSaving(): Cancelable {
		state = EntryState.SAVING
		restore = false
		return dropFlush()
	}
}

private enum class EntryState {
	LOADING,
	READY,
	SAVING,
	FREEING,
	ABSENT
}
