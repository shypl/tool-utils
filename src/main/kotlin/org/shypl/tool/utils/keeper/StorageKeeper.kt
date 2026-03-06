package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.TemporalAssistant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class StorageKeeper<I : Any, E : Any, M : E, R : M>(
	assistant: TemporalAssistant,
	lifetime: Duration,
	loadLimit: Duration = 10.seconds,
	private val errorHandler: ErrorHandler,
	private val storage: Storage<I, R>,
) : AbstractKeeper<I, E, M, R>(assistant, lifetime, loadLimit) {
	
	constructor(
		assistant: TemporalAssistant,
		lifetime: Duration,
		loadLimit: Duration = 10.seconds,
		errorHandler: ErrorHandler,
		load: (I) -> R,
		save: (I, R) -> Unit,
		dispose: (I, R) -> Unit,
	) : this(assistant, lifetime, loadLimit, errorHandler, object : Storage<I, R> {
		override fun loadEntity(id: I) = load(id)
		override fun saveEntity(id: I, entity: R) = save(id, entity)
		override fun freeEntity(id: I, entity: R) = dispose(id, entity)
	})
	
	override fun load(id: I) = storage.loadEntity(id)
	
	override fun save(id: I, entity: R) = storage.saveEntity(id, entity)
	
	override fun free(id: I, entity: R) = storage.freeEntity(id, entity)
	
	override fun handleError(message: String, error: Throwable?) {
		errorHandler.handleErrorFullSafety(message, error)
	}
}

