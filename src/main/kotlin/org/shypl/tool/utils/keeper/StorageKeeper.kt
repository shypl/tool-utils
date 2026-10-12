package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.Closeable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.AssistantTask
import org.shypl.tool.utils.assistant.TemporalAssistant
import org.shypl.tool.utils.fatal
import org.shypl.tool.utils.handleCaughtError
import org.shypl.tool.utils.handleErrorFullSafety
import org.shypl.tool.utils.catching
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * [Keeper] over a [Storage], made for entities that are held most of the time (e.g. players online)
 * and read mostly while held.
 *
 * - An entity that is not held is flushed (saved if changed, then freed) after [lifetime] without access
 *   (the idle time counts from the last release or [get] / [touch]).
 * - A timer is planned only for an entity that is not held: on the last release or after a load by [get].
 *   It is never canceled on a new hold: when it fires, it does nothing if the entity is held, and plans itself
 *   again for the rest of the time if the entity was accessed meanwhile. So holds, releases and reads cost no
 *   assistant calls, except the release that leaves the entity unheld without a pending timer.
 * - [get] / [touch] of a loaded entity take no locks.
 * - An entity is saved only if a change of it was committed (a lease released or [Lease.commit]) since its last save.
 *   Saves of an entity never overlap: [save], [flush] and [close] wait for a save in progress, so when they return,
 *   all changes committed before the call are saved (unless the save failed).
 * - [loadLimit] — the longest time to wait for an entity being loaded or freed by another thread.
 * - [close] saves and frees all entities, held ones too (holding an entity at close is an error of the holder).
 *
 * Held entities are saved concurrently with their holders ([save], [flush], [close]), so an entity must tolerate
 * a concurrent read by [Storage.saveEntity] (e.g. both synchronize on the entity).
 *
 * [Storage.saveEntity] / [Storage.freeEntity] errors are reported to [errorHandler]: an entity that failed to save
 * stays changed and is flushed again after [lifetime], an entity that failed to free is removed anyway.
 * [Storage.loadEntity] errors are thrown to the caller and to all callers that waited for that load.
 *
 * The [storage] is called without locks and must not access this keeper.
 */
class StorageKeeper<I : Any, E : Any>(
	private val assistant: TemporalAssistant,
	private val errorHandler: ErrorHandler,
	lifetime: Duration,
	private val storage: Storage<I, E>,
	loadLimit: Duration = 10.seconds,
	timeSource: TimeSource = TimeSource.Monotonic,
) : Keeper<I, E, E>, Closeable {

	constructor(
		assistant: TemporalAssistant,
		errorHandler: ErrorHandler,
		lifetime: Duration,
		load: (I) -> E,
		save: (I, E) -> Unit,
		free: (I, E) -> Unit,
		loadLimit: Duration = 10.seconds,
		timeSource: TimeSource = TimeSource.Monotonic,
	) : this(assistant, errorHandler, lifetime, object : Storage<I, E> {
		override fun loadEntity(id: I) = load(id)
		override fun saveEntity(id: I, entity: E) = save(id, entity)
		override fun freeEntity(id: I, entity: E) = free(id, entity)
	}, loadLimit, timeSource)

	private val entries = ConcurrentHashMap<I, Entry<I, E>>()
	private val origin = timeSource.markNow()
	private val lifetimeNanos = lifetime.inWholeNanoseconds
	private val loadLimitNanos = loadLimit.inWholeNanoseconds

	@Volatile
	private var closed = false

	init {
		require(!lifetime.isNegative()) { "Lifetime must not be negative" }
		require(!loadLimit.isNegative()) { "Load limit must not be negative" }
	}

	override fun get(id: I): E {
		return acquire(id, hold = false, load = true)!!.entity
	}

	override fun touch(id: I): E? {
		return acquire(id, hold = false, load = false)?.entity
	}

	override fun hold(id: I): Lease<E> {
		return EntryLease(acquire(id, hold = true, load = true)!!)
	}

	override fun touchHold(id: I): Lease<E>? {
		return acquire(id, hold = true, load = false)?.let(::EntryLease)
	}

	/**
	 * Saves all changed entities and frees those that are not held. Held entities are saved concurrently with
	 * their holders and stay loaded. Waits for saves in progress and for frees in progress by other threads
	 * (up to `loadLimit` each). Errors are reported to the [errorHandler]. Doesn't prevent new loads.
	 *
	 * @return `true` if no entities are left
	 */
	fun flush(): Boolean {
		for (entry in entries.values) {
			flush(entry, Flush.MANUAL)
			awaitReporting(entry, State.FREEING, "freeing", "flush")
		}
		return entries.isEmpty()
	}

	/**
	 * Saves all changed entities, keeping them loaded. Held entities are saved concurrently with their holders.
	 * Waits for saves in progress. Errors are reported to the [errorHandler].
	 */
	fun save() {
		for (entry in entries.values) {
			val save = entry.lock.withLock {
				entry.awaitSaving()
				entry.state == State.READY && entry.startSaving()
			}
			if (save) {
				store(entry)?.let { errorHandler.handleCaughtError("Entry[${entry.id}] save failed", it) }
			}
		}
	}

	/**
	 * Saves and frees all entities. When it returns normally, no entities are left and no timers are planned.
	 *
	 * - New loads and holds are refused from the start of the call: [get] of an absent entity and [hold] throw,
	 *   [touchHold] returns `null`. A load that ends after the start is discarded (the entity is freed, the load
	 *   fails).
	 * - Loads and frees in progress are awaited (up to `loadLimit` each), saves in progress are awaited.
	 * - A held entity is an error of its holder: it is reported to the [errorHandler], saved even without released
	 *   leases and freed anyway; its leases stay valid only for [Lease.release], which does nothing. Changes made
	 *   through them after the save are lost. A release during the save is saved too.
	 * - Errors are reported to the [errorHandler]. An entity that failed to save stays loaded: then, after all
	 *   entities are processed, an [IllegalStateException] is thrown, and the call can be repeated.
	 *
	 * @throws IllegalStateException if some entities are left (failed save, load timeout)
	 */
	override fun close() {
		closed = true
		val left = ArrayList<I>()

		for (entry in entries.values) {
			if (!awaitReporting(entry, State.LOADING, "load", "close")) {
				left.add(entry.id)
				continue
			}
			flush(entry, Flush.CLOSE)
			// the entity may be freed by another thread (a timer or a concurrent close): wait for it to leave
			if (!awaitReporting(entry, State.FREEING, "freeing", "close")) left.add(entry.id)
		}

		// an entry is left only by a failed save; entries of loads started after the start are discarded by the loads
		for (entry in entries.values) {
			if (entry.state == State.READY && entry.id !in left) left.add(entry.id)
		}
		check(left.isEmpty()) { "Keeper is closed with entities left: $left" }
	}

	/**
	 * Returns `false` if waiting failed (reported to the [errorHandler]).
	 */
	private fun awaitReporting(entry: Entry<I, E>, state: State, action: String, during: String): Boolean {
		return try {
			entry.lock.withLock { entry.awaitWhile(state, action, loadLimitNanos) }
			true
		}
		catch (e: Throwable) {
			errorHandler.handleCaughtError("Entry[${entry.id}] waiting for $action on $during failed", e)
			false
		}
	}

	/**
	 * Calls [action] for each loaded entity, without accessing it (the flush is not postponed).
	 */
	fun forEach(action: (I, E) -> Unit) {
		for (entry in entries.values) {
			if (entry.state == State.READY) action(entry.id, entry.entity)
		}
	}

	private fun now(): Long {
		return origin.elapsedNow().inWholeNanoseconds
	}

	/**
	 * Returns the loaded entry and records the access, holds it if [hold].
	 * If the entity is absent, loads it if [load], otherwise returns `null`.
	 */
	private fun acquire(id: I, hold: Boolean, load: Boolean): Entry<I, E>? {
		while (true) {
			val entry = entries[id] ?: if (load) {
				var created: Entry<I, E>? = null
				val e = entries.computeIfAbsent(id) { Entry<I, E>(it).also { n -> created = n } }
				if (e === created) return performLoad(e, hold)
				e
			}
			else {
				return null
			}

			// lock-free read: the usual case is an entity held by someone else
			if (!hold && entry.state == State.READY) {
				if (entry.holds == 0) entry.lastAccess = now()
				return entry
			}

			entry.lock.withLock {
				if (entry.state == State.LOADING) {
					if (!load) return null
					entry.awaitWhile(State.LOADING, "load", loadLimitNanos)
				}
				when (entry.state) {
					State.READY   -> {
						if (hold) {
							// checked under the entry lock: close() either sees this hold or the hold sees the close
							if (closed) {
								if (!load) return null
								throw IllegalStateException("Keeper is closed")
							}
							entry.holds += 1
						}
						else if (entry.holds == 0) {
							entry.lastAccess = now()
						}
						return entry
					}

					State.FREEING -> {
						if (!load) return null
						entry.awaitWhile(State.FREEING, "freeing", loadLimitNanos)
					}

					State.GONE    -> {
						if (!load) return null
						entry.loadError?.let { throw IllegalStateException("Entry[$id] load failed", it) }
					}

					State.LOADING -> throw IllegalStateException("Entry[$id] unexpected loading")
				}
			}
			// the entry is gone: retry with a new one
		}
	}

	private fun performLoad(entry: Entry<I, E>, hold: Boolean): Entry<I, E> {
		val entity = try {
			// checked after the entry is created: close() either sees the entry or the load sees the close
			check(!closed) { "Keeper is closed" }
			storage.loadEntity(entry.id)
		}
		catch (e: Throwable) {
			failLoad(entry, e)
			if (e is InterruptedException) Thread.currentThread().interrupt()
			if (e.fatal) throw e
			throw IllegalStateException("Entry[${entry.id}] load failed", e)
		}

		var planned: Timer<I, E>? = null
		val discard = entry.lock.withLock {
			// a load that ends after close() started is not kept: close() may have already passed this entry
			if (closed) return@withLock true
			entry.entity = entity
			if (hold) {
				entry.holds = 1
			}
			else {
				entry.lastAccess = now()
				planned = planTimer(entry)
			}
			entry.state = State.READY
			entry.changed.signalAll()
			false
		}
		
		if (discard) {
			val error = IllegalStateException("Keeper is closed")
			try {
				storage.freeEntity(entry.id, entity)
			}
			catch (e: Throwable) {
				errorHandler.handleCaughtError("Entry[${entry.id}] free failed", e)
			}
			finally {
				failLoad(entry, error)
			}
			throw IllegalStateException("Entry[${entry.id}] load failed", error)
		}
		
		planned?.let(::startTimer)
		return entry
	}
	
	/**
	 * Removes the entry whose load failed with the [error]: the waiters of the load get it.
	 */
	private fun failLoad(entry: Entry<I, E>, error: Throwable) {
		entries.remove(entry.id, entry)
		entry.lock.withLock {
			entry.loadError = error
			entry.state = State.GONE
			entry.changed.signalAll()
		}
	}
	
	/**
	 * Saves the entity if needed and frees it:
	 * - [Flush.TIMER] — only an unheld entity idle for `lifetime`; if it was accessed meanwhile, the timer is planned
	 *   again for the rest of the time;
	 * - [Flush.MANUAL] — saves a changed entity, frees it if it is not held;
	 * - [Flush.CLOSE] — saves a changed or held entity and frees it anyway; saves again if a lease was released
	 *   during the save.
	 */
	private fun flush(entry: Entry<I, E>, mode: Flush) {
		var reported = false
		
		while (true) {
			var dropped: Timer<I, E>? = null
			var planned: Timer<I, E>? = null
			var save = false
			var held = 0
			
			val postpone = entry.lock.withLock {
				entry.awaitSaving()
				if (entry.state != State.READY || (mode == Flush.TIMER && entry.holds != 0)) return
				if (mode != Flush.TIMER) {
					// the timer of a held entity is stale, and an unheld one is flushed now
					dropped = entry.timer
					entry.timer = null
				}
				val idle = mode != Flush.TIMER || now() - entry.lastAccess >= lifetimeNanos
				if (idle) {
					if (mode == Flush.CLOSE) held = entry.holds
					// on close changes under unreleased leases are saved too: there is no later save for them
					save = if (held != 0) entry.forceSaving() else entry.startSaving()
				}
				else {
					planned = planTimer(entry)
				}
				!idle
			}
			
			dropped?.let(::cancelTimer)
			if (postpone) {
				planned?.let(::startTimer)
				return
			}
			
			if (held != 0 && !reported) {
				reported = true
				errorHandler.handleErrorFullSafety("Entry[${entry.id}] is held on close ($held leases): it is saved and freed anyway")
			}
			
			val error = if (save) store(entry) else null
			var free = false
			var again = false
			dropped = null
			
			entry.lock.withLock {
				// another save may have started since the lock was released: free only after it
				entry.awaitSaving()
				if (entry.state == State.READY) {
					val freeable = error == null && !entry.dirty && when (mode) {
						Flush.TIMER  -> entry.holds == 0 && now() - entry.lastAccess >= lifetimeNanos
						Flush.MANUAL -> entry.holds == 0
						Flush.CLOSE  -> true
					}
					when {
						freeable                            -> {
							entry.state = State.FREEING
							// leases left by close() can only be released, which does nothing
							entry.holds = 0
							dropped = entry.timer
							entry.timer = null
							free = true
						}
						
						// a lease was released during the save
						mode == Flush.CLOSE && error == null -> again = true
						
						// accessed or changed during the save, or the save failed: flush again later
						entry.holds == 0                    -> {
							if (error != null) entry.lastAccess = now()
							planned = planTimer(entry)
						}
					}
				}
			}
			
			dropped?.let(::cancelTimer)
			planned?.let(::startTimer)
			
			// the entry is consistent before the error is reported: a fatal one is rethrown
			error?.let { errorHandler.handleCaughtError("Entry[${entry.id}] save failed", it) }
			
			if (again) continue
			
			if (free) {
				try {
					storage.freeEntity(entry.id, entry.entity)
				}
				catch (e: Throwable) {
					errorHandler.handleCaughtError("Entry[${entry.id}] free failed", e)
				}
				finally {
					entries.remove(entry.id, entry)
					entry.lock.withLock {
						entry.state = State.GONE
						entry.changed.signalAll()
					}
				}
			}
			return
		}
	}

	/**
	 * Saves the entity marked by [Entry.startSaving]. Returns the save error to report.
	 */
	private fun store(entry: Entry<I, E>): Throwable? {
		val error = try {
			storage.saveEntity(entry.id, entry.entity)
			null
		}
		catch (e: Throwable) {
			e
		}
		entry.lock.withLock {
			entry.saving = false
			if (error != null) entry.dirty = true
			entry.changed.signalAll()
		}
		return error
	}

	/**
	 * Called under the entry lock. Returns a new timer to start outside the lock, or `null` if one is already
	 * planned or the keeper is closed.
	 */
	private fun planTimer(entry: Entry<I, E>): Timer<I, E>? {
		if (closed || entry.timer != null) return null
		return Timer(entry).also { entry.timer = it }
	}

	/**
	 * Schedules the [timer] for the rest of the idle time. Called outside the entry lock: the assistant may report
	 * to the [errorHandler].
	 */
	private fun startTimer(timer: Timer<I, E>) {
		val entry = timer.entry
		val delay = (lifetimeNanos - (now() - entry.lastAccess)).coerceAtLeast(0)

		val task = try {
			assistant.schedule(delay.nanoseconds) { expire(timer) }
		}
		catch (e: Throwable) {
			dropTimer(timer)
			errorHandler.handleCaughtError("Entry[${entry.id}] flush planning failed", e)
			return
		}

		if (!task.scheduled) {
			dropTimer(timer)
			errorHandler.handleErrorFullSafety("Entry[${entry.id}] flush is not planned: assistant refused it")
			return
		}

		timer.task = task
		// dropped while scheduling: whoever dropped it could not see the task to cancel it
		if (entry.lock.withLock { entry.timer !== timer }) cancelTimer(timer)
	}

	private fun dropTimer(timer: Timer<I, E>) {
		val entry = timer.entry
		entry.lock.withLock {
			if (entry.timer === timer) entry.timer = null
		}
	}

	private fun cancelTimer(timer: Timer<I, E>) {
		val task = timer.task ?: return
		errorHandler.catching({ "Entry[${timer.entry.id}] flush cancel failed" }) { task.cancel() }
	}

	private fun expire(timer: Timer<I, E>) {
		val entry = timer.entry
		entry.lock.withLock {
			if (entry.timer !== timer) return
			entry.timer = null
		}
		flush(entry, Flush.TIMER)
	}

	private inner class EntryLease(private val entry: Entry<I, E>) : Lease<E> {
		/**
		 * Written under the entry lock.
		 */
		@Volatile
		private var released = false

		override val entity: E
			get() {
				check(!released) { "Entry[${entry.id}] lease is released" }
				return entry.entity
			}

		override fun commit() {
			entry.lock.withLock {
				check(!released) { "Entry[${entry.id}] lease is released" }
				// freed by close() while held: the hold is already reported
				if (entry.state == State.READY) entry.dirty = true
			}
		}

		override fun release() {
			var planned: Timer<I, E>? = null

			entry.lock.withLock {
				check(!released) { "Entry[${entry.id}] lease is already released" }
				released = true
				// freed by close() while held: the hold is already reported
				if (entry.state != State.READY) return
				entry.dirty = true
				entry.holds -= 1
				if (entry.holds == 0) {
					entry.lastAccess = now()
					planned = planTimer(entry)
				}
			}

			planned?.let(::startTimer)
		}

		override fun toString(): String {
			return "Lease(Entry[${entry.id}]${if (released) ", released" else ""})"
		}
	}

	/**
	 * Fields are guarded by [lock]; the volatile ones are also read without it. An entry leaves the map only
	 * in the [State.FREEING] or [State.GONE] state and becomes [State.GONE] after it, so a waiter that sees
	 * [State.GONE] can retry without spinning on the same entry.
	 */
	private class Entry<I : Any, E : Any>(val id: I) {
		val lock = ReentrantLock()

		/**
		 * Signaled on every change of [state] and [saving].
		 */
		val changed: Condition = lock.newCondition()

		@Volatile
		var state = State.LOADING

		/**
		 * Written before [state] becomes [State.READY].
		 */
		lateinit var entity: E
		var loadError: Throwable? = null

		@Volatile
		var holds = 0

		/**
		 * Time of the last release or read of the unheld entity: the idle time counts from it.
		 */
		@Volatile
		var lastAccess = 0L

		/**
		 * A change was committed since the last save started: the entity may have unsaved changes.
		 */
		var dirty = false
		var saving = false

		/**
		 * The planned flush timer: at most one per entry, stale if the entity was held again.
		 */
		var timer: Timer<I, E>? = null

		fun startSaving(): Boolean {
			if (!dirty) return false
			dirty = false
			saving = true
			return true
		}

		fun forceSaving(): Boolean {
			dirty = false
			saving = true
			return true
		}

		fun awaitSaving() {
			while (saving) changed.awaitUninterruptibly()
		}

		fun awaitWhile(state: State, action: String, limitNanos: Long) {
			var nanos = limitNanos
			while (this.state == state) {
				if (nanos <= 0) throw IllegalStateException("Entry[$id] $action timeout")
				nanos = try {
					changed.awaitNanos(nanos)
				}
				catch (e: InterruptedException) {
					Thread.currentThread().interrupt()
					throw IllegalStateException("Entry[$id] waiting for $action interrupted", e)
				}
			}
		}
	}

	private class Timer<I : Any, E : Any>(val entry: Entry<I, E>) {
		@Volatile
		var task: AssistantTask? = null
	}

	private enum class Flush {
		TIMER,
		MANUAL,
		CLOSE
	}

	private enum class State {
		LOADING,
		READY,
		FREEING,
		GONE
	}
}
