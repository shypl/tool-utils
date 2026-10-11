package org.shypl.tool.utils.event

/**
 * Channel of events of type [E]: observers registered for a type receive events emerged to it by an [EventEmerger].
 *
 * Contract of the implementations: all calls (observe, cancel of an observer, dispatch, clear) take effect strictly
 * in call order, like tasks of a [org.shypl.tool.utils.worker.Worker]. A call made by an observer during an event
 * delivery takes effect after that delivery: an observer added, canceled or cleared during it is not affected by it,
 * events dispatched during it are delivered after it in the order of dispatching.
 */
interface EventChannel<E : Any> : EventDispatcher<E>, EventDealer<E>
