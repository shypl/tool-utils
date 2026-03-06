package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.assistant.TemporalAssistant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

abstract class AbstractKeeper<I : Any, E : Any, M : E, R : M>(
	private val assistant: TemporalAssistant,
	private val lifetime: Duration,
	private val loadLimit: Duration = 10.seconds,
) : Keeper<I, E, M> {
	
	private val entities = ConcurrentHashMap<I, Entry<R>>()
	
	protected abstract fun load(id: I): R
	
	protected abstract fun save(id: I, entity: R)
	
	protected abstract fun free(id: I, entity: R)
	
	protected abstract fun handleError(message: String, error: Throwable? = null)
	
	override fun touch(id: I): R? {
		val entry = entities[id] ?: return null
		
		synchronized(entry) {
			if (entry.state == EntryState.SAVING) {
				entry.restore = true
				return entry.entity
			}
			if (entry.state == EntryState.READY) {
				tryScheduleFlush(id, entry)
				return entry.entity
			}
		}
		
		return null
	}
	
	override fun get(id: I): R {
		return doGet(id, false)
	}
	
	override fun hold(id: I): R {
		return doGet(id, true)
	}
	
	private fun doGet(id: I, hold: Boolean): R {
		while (true) {
			var load = false
			var freeing: Entry<R>? = null
			
			val entry = entities.compute(id) { id, prev ->
				if (prev == null) {
					load = true
					Entry<R>().also {
						if (hold) it.holds = 1
					}
				}
				else {
					synchronized(prev) {
						if (prev.state == EntryState.FREEING) {
							freeing = prev
						}
						else {
							if (prev.state == EntryState.SAVING) {
								prev.restore = true
							}
							if (hold) {
								prev.holds += 1
								prev.flusher.cancel()
							}
							else {
								tryScheduleFlush(id, prev)
							}
						}
					}
					prev
				}
			}
			
			if (entry == null) {
				throw RuntimeException("Entry[$id] compute failed")
			}
			
			if (freeing != null) {
				if (!awaitLatch(freeing.freeLatch, id)) {
					throw RuntimeException("Entry[$id] freeing timeout")
				}
				continue
			}
			
			if (load) {
				try {
					entry.state = EntryState.LOADING
					val entity = load(id)
					
					synchronized(entry) {
						entry.entity = entity
						entry.state = EntryState.READY
						if (!hold) scheduleFlush(id, entry)
						return entry.entity
					}
				}
				catch (e: Throwable) {
					synchronized(entry) {
						entry.state = EntryState.ABSENT
						entry.flusher.cancel()
					}
					entities.remove(id, entry)
					entry.freeLatch.countDown()
					throw RuntimeException("Entry[$id] load failed", e)
				}
				finally {
					entry.loadLatch.countDown()
				}
			}
			
			val completed = awaitLatch(entry.loadLatch, id)
			
			if (!completed) {
				throw RuntimeException("Entry[$id] load timeout")
			}
			
			synchronized(entry) {
				if (entry.state == EntryState.READY) {
					return entry.entity
				}
				if (entry.state == EntryState.SAVING) {
					entry.restore = true
					return entry.entity
				}
				if (entry.state == EntryState.FREEING) {
					continue
				}
				throw RuntimeException("Entry[$id] is not exist")
			}
		}
	}
	
	private fun awaitLatch(latch: CountDownLatch, id: I): Boolean {
		try {
			return latch.await(loadLimit.inWholeNanoseconds, TimeUnit.NANOSECONDS)
		}
		catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			throw RuntimeException("Entry[$id] waiting thread interrupted", e)
		}
	}
	
	private fun tryScheduleFlush(id: I, entry: Entry<R>) {
		if (entry.holds == 0) {
			scheduleFlush(id, entry)
		}
	}
	
	private fun scheduleFlush(id: I, entry: Entry<R>) {
		entry.flusher.cancel()
		entry.flusher = assistant.schedule(lifetime) { doFlush(id) }
	}
	
	final override fun release(id: I) {
		var excess = false
		val entry = entities.computeIfPresent(id) { id: I, entry: Entry<R> ->
			synchronized(entry) {
				if (entry.holds > 0) {
					entry.holds -= 1
					if (entry.holds == 0) {
						scheduleFlush(id, entry)
					}
					entry
				}
				else {
					excess = true
					entry
				}
			}
		}
		if (entry == null) {
			throw RuntimeException("Entry[$id] is not exist")
		}
		if (excess) {
			throw RuntimeException("Entry[$id] excess releases")
		}
	}
	
	
	fun flush(): Boolean {
		entities.keys.forEach { doFlush(it) }
		return entities.isEmpty()
	}
	
	private fun doFlush(id: I) {
		var save = false
		
		val entry = entities.computeIfPresent(id) { _, e ->
			synchronized(e) {
				if (e.holds == 0 && e.state == EntryState.READY) {
					e.state = EntryState.SAVING
					e.flusher.cancel()
					save = true
				}
				e
			}
		}
		
		if (entry == null) return
		
		if (save) {
			
			val saved = try {
				save(id, entry.entity)
				true
			}
			catch (e: Throwable) {
				handleError("Entry[$id] save failed", e)
				synchronized(entry) {
					if (entry.state == EntryState.SAVING) {
						entry.state = EntryState.READY
						entry.restore = false
						tryScheduleFlush(id, entry)
					}
				}
				false
			}
			
			if (saved) {
				var free = false
				
				synchronized(entry) {
					if (entry.holds > 0 || entry.restore) {
						entry.state = EntryState.READY
						entry.restore = false
						tryScheduleFlush(id, entry)
					}
					else {
						entry.state = EntryState.FREEING
						free = true
					}
				}
				
				if (free) {
					try {
						free(id, entry.entity)
					}
					catch (e: Throwable) {
						handleError("Entry[$id] free failed", e)
					}
					finally {
						entities.remove(id, entry)
						entry.flusher.cancel()
						entry.freeLatch.countDown()
					}
				}
				
			}
		}
	}
}

private class Entry<E : Any>() {
	var state = EntryState.NEW
	var holds = 0
	var flusher = Cancelable.DUMMY
	lateinit var entity: E
	var restore = false
	val loadLatch = CountDownLatch(1)
	val freeLatch = CountDownLatch(1)
}

private enum class EntryState {
	NEW,
	LOADING,
	READY,
	SAVING,
	FREEING,
	ABSENT
}