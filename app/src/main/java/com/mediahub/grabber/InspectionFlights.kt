package com.mediahub.grabber

import kotlinx.coroutines.*

/** Active work only. A screen owns a subscription, not another screen's process. */
internal class InspectionFlights<T> {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private class Flight<T>(val request: MetadataRequest, val task: Deferred<T>, var users: Int = 0)
    private val flights = mutableMapOf<String, Flight<T>>()
    suspend fun await(key: String, consumer: MetadataRequest, work: suspend (MetadataRequest) -> T): T {
        if (consumer.cancelled) throw CancellationException("Inspection cancelled")
        val f = synchronized(this) {
            val existing = flights[key]
            val chosen = if (existing != null) existing else {
                check(flights.size < 32) { "Too many active inspections" }
                val owned = MetadataRequest()
                Flight(owned, scope.async(start = CoroutineStart.LAZY) { work(owned) }).also { flights[key] = it }
            }
            chosen.users++
            chosen
        }
        f.task.start()
        try {
            while (!f.task.isCompleted) {
                currentCoroutineContext().ensureActive()
                if (consumer.cancelled) throw CancellationException("Inspection cancelled")
                delay(25)
            }
            if (consumer.cancelled) throw CancellationException("Inspection cancelled")
            return f.task.await()
        } finally {
            synchronized(this) {
                f.users--
                if (f.users == 0) {
                    if (flights[key] === f) flights.remove(key)
                    f.request.cancel(); f.task.cancel()
                }
            }
        }
    }
    @Synchronized fun subscribers(key: String) = flights[key]?.users ?: 0
    fun close() { synchronized(this) { flights.values.forEach { it.request.cancel() }; flights.clear() }; scope.cancel() }
}
