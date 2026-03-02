package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.MediatorCancelable
import org.shypl.tool.utils.assistant.TemporalAssistant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.function.BiFunction

abstract class AbstractKeeper<I : Any, E : Any, M : E, R : M>(
	private val assistant: TemporalAssistant,
	private val lifetime: Long,
	private val lifetimeUnit: TimeUnit,
) : Keeper<I, E, M> {
	
	private val entities = ConcurrentHashMap<I, Entry<R>>()
	
	init {
		require(lifetime > 0)
	}
	
	protected abstract fun load(id: I): R
	
	protected abstract fun save(id: I, entity: R)
	
	protected abstract fun free(id: I, entity: R)
	
	protected abstract fun handleError(message: String, error: Throwable? = null)
	
	override fun touch(id: I): R? {
		return entities.computeIfPresent(id, touchMapper)?.entity
	}
	
	private val touchMapper = BiFunction { id: I, entry: Entry<R> ->
		synchronized(entry) {
			if (entry.holds == 0) scheduleFlush(id, entry)
		}
		entry
	}
	
	override fun get(id: I): R {
		return entities.compute(id, getMapper)?.entity ?: throw RuntimeException("Fail to get entity (id: $id)")
	}
	
	private val getMapper = BiFunction { id: I, entry: Entry<R>? ->
		if (entry == null) {
			try {
				Entry(load(id)).also {
					synchronized(it) {
						scheduleFlush(id, it)
					}
				}
			}
			catch (e: Throwable) {
				handleError("Fail to load entity (id: $id)", e)
				null
			}
		}
		else {
			synchronized(entry) {
				if (entry.holds == 0) scheduleFlush(id, entry)
			}
			entry
		}
	}
	
	final override fun hold(id: I): R {
		return entities.compute(id, holdMapper)?.entity ?: throw RuntimeException("Fail to hold entity (id: $id)")
	}
	
	private val holdMapper = BiFunction { id: I, entry: Entry<R>? ->
		if (entry == null) {
			try {
				Entry(load(id)).also {
					synchronized(it) {
						it.holds = 1
					}
				}
			}
			catch (e: Throwable) {
				handleError("Fail to load entity (id: $id)", e)
				null
			}
		}
		else {
			synchronized(entry) {
				entry.holds += 1
				entry.flusher.cancel()
				entry.flusher = Cancelable.DUMMY
			}
			entry
		}
	}
	
	final override fun release(id: I) {
		entities.compute(id, releaseMapper)
	}
	
	private val releaseMapper = BiFunction { id: I, entry: Entry<R>? ->
		if (entry == null) {
			handleError("Entity is not hold (id: $id)")
		}
		else {
			synchronized(entry) {
				var holds = entry.holds
				if (holds <= 0) {
					val message = "Excess entity releases (id: $id, holds: $holds)"
					holds = 0
					handleError(message)
				}
				else {
					holds -= 1
				}
				entry.holds = holds
				if (holds == 0) {
					scheduleFlush(id, entry)
				}
			}
			
		}
		entry
	}
	
	fun flush(): Boolean {
		entities.keys.toList().forEach {
			entities.computeIfPresent(it, flushMapper)
		}
		return entities.isEmpty()
	}
	
	private val flushMapper = BiFunction { id: I, entry: Entry<R> ->
		internalFlush(id, entry)
	}
	
	private fun internalFlush(id: I, entry: Entry<R>): Entry<R>? {
		try {
			save(id, entry.entity)
		}
		catch (e: Throwable) {
			handleError("Fail to flush entity (id: $id)", e)
		}
		
		val r = synchronized(entry) {
			if (entry.holds == 0) {
				entry.flusher.cancel()
				entry.flusher = Cancelable.DUMMY
				null
			}
			else {
				entry
			}
		}
		
		if (r == null) {
			try {
				free(id, entry.entity)
			}
			catch (e: Throwable) {
				handleError("Fail to free entity (id: $id)", e)
			}
		}
		return r
	}
	
	private fun scheduleFlush(id: I, entry: Entry<R>) {
		entry.flusher.cancel()
		val flusher = MediatorCancelable()
		entry.flusher = flusher
		flusher.assign(assistant.schedule(lifetime, lifetimeUnit) {
			entities.computeIfPresent(id) { _, e ->
				if (e.flusher === flusher) internalFlush(id, e) else e
			}
		})
	}
	
	private class Entry<E : Any>(val entity: E) {
		@Volatile var holds = 0
		@Volatile var flusher = Cancelable.DUMMY
	}
}