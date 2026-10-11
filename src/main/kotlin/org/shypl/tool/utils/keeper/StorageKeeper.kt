package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.TemporalAssistant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class StorageKeeper<I : Any, E : Any>(
	assistant: TemporalAssistant,
	errorHandler: ErrorHandler,
	lifetime: Duration,
	private val storage: Storage<I, E>,
	loadLimit: Duration = 10.seconds,
) : AbstractKeeper<I, E>(assistant, errorHandler, lifetime, loadLimit) {
	
	constructor(
		assistant: TemporalAssistant,
		errorHandler: ErrorHandler,
		lifetime: Duration,
		load: (I) -> E,
		save: (I, E) -> Unit,
		free: (I, E) -> Unit,
		loadLimit: Duration = 10.seconds,
	) : this(assistant, errorHandler, lifetime, object : Storage<I, E> {
		override fun loadEntity(id: I) = load(id)
		override fun saveEntity(id: I, entity: E) = save(id, entity)
		override fun freeEntity(id: I, entity: E) = free(id, entity)
	}, loadLimit)
	
	override fun loadEntity(id: I) = storage.loadEntity(id)
	
	override fun saveEntity(id: I, entity: E) = storage.saveEntity(id, entity)
	
	override fun freeEntity(id: I, entity: E) = storage.freeEntity(id, entity)
}
