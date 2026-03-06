package org.shypl.tool.utils.keeper

interface Storage<I : Any, E : Any> {
	fun loadEntity(id: I): E
	
	fun saveEntity(id: I, entity: E)
	
	fun freeEntity(id: I, entity: E)
}