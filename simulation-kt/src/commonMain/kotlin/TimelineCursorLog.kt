package space.kscience.simulation

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

internal class ObserverDelivery<E : Any>(
    scope: CoroutineScope,
    collectorContext: CoroutineContext,
    private val observerTime: MutableStateFlow<Instant>,
    private val onTimeAdvanced: (Instant) -> Unit,
    collector: suspend Flow<E>.() -> Unit,
) {
    private class Delivery<E>(
        val event: E,
        val time: Instant,
        val ack: CompletableDeferred<Unit> = CompletableDeferred(),
    )

    private class ObserverClosedException : IllegalStateException("Observer closed")

    private val closed = MutableStateFlow(false)
    private val closeDispatched = MutableStateFlow(false)
    val isClosed: Boolean get() = closed.value

    private val channel = Channel<Delivery<E>>(
        capacity = Channel.RENDEZVOUS,
        onUndeliveredElement = { it.ack.completeExceptionally(ObserverClosedException()) },
    )

    private val collectJob: Job = scope.launch(collectorContext.minusKey(Job)) {
        var inFlight: Delivery<E>? = null
        try {
            flow {
                for (delivery in channel) {
                    inFlight = delivery
                    if (delivery.time > observerTime.value) {
                        observerTime.value = delivery.time
                        onTimeAdvanced(delivery.time)
                    }
                    emit(delivery.event)
                    delivery.ack.complete(Unit)
                    inFlight = null
                }
            }.collector()
        } catch (t: Throwable) {
            closed.value = true
            channel.close()
            val delivered = if (t is CancellationException) {
                inFlight?.ack?.completeExceptionally(ObserverClosedException())
                false
            } else {
                inFlight?.ack?.completeExceptionally(t) == true
            }
            inFlight = null
            if (!delivered) throw t
        } finally {
            closed.value = true
            channel.close()
            inFlight?.ack?.completeExceptionally(ObserverClosedException())
            inFlight = null
        }
    }

    init {
        collectJob.invokeOnCompletion {
            closed.value = true
            channel.close()
        }
    }

    suspend fun sendAndAwait(event: E, eventTime: Instant): Boolean {
        if (closed.value) return false
        val delivery = Delivery(event, eventTime)
        return try {
            channel.send(delivery)
            delivery.ack.await()
            true
        } catch (_: ObserverClosedException) {
            false
        } catch (e: ClosedSendChannelException) {
            if (closed.value) false else throw e
        }
    }

    fun close(): Boolean {
        if (!closeDispatched.compareAndSet(false, true)) return false
        closed.value = true
        channel.close()
        collectJob.cancel()
        return true
    }
}

internal class TimelineCursorLog<E : Any>(
    startTime: Instant,
) {
    internal class Entry<E>(val time: Instant, val event: E)

    internal sealed interface PollResult<out E> {
        data class Event<E>(val event: E, val time: Instant) : PollResult<E>
        data object Done : PollResult<Nothing>
    }

    private val mutex = Mutex()
    private val entries = ArrayDeque<Entry<E>>()
    private val readers = mutableMapOf<Long, Long>()
    private var firstCursor: Long = 0L
    private var nextCursor: Long = 0L
    private var nextReaderId: Long = 0L
    private var sealedThrough: Instant = startTime
    private var completedThrough: Instant = Instant.DISTANT_PAST
    private var finished: Boolean = false
    private var failure: Throwable? = null
    private var changed: CompletableDeferred<Unit> = CompletableDeferred()
    private val _lastEvent = MutableStateFlow<E?>(null)

    val lastEvent: E? get() = _lastEvent.value

    private fun notifyChangedLocked() {
        val current = changed
        changed = CompletableDeferred()
        current.complete(Unit)
    }

    private fun evictLocked() {
        if (readers.isEmpty()) return
        val minCursor = readers.values.min()
        while (firstCursor < minCursor && entries.isNotEmpty()) {
            entries.removeFirst()
            firstCursor++
        }
    }

    suspend fun sealedThrough(): Instant = mutex.withLock { sealedThrough }

    suspend fun registerReader(): Long = mutex.withLock {
        val id = nextReaderId++
        readers[id] = readers.values.maxOrNull() ?: firstCursor
        evictLocked()
        notifyChangedLocked()
        id
    }

    suspend fun unregisterReader(readerId: Long) {
        mutex.withLock {
            if (readers.remove(readerId) != null) {
                evictLocked()
                notifyChangedLocked()
            }
        }
    }

    suspend fun append(
        event: E,
        eventTime: Instant,
        capacity: Int = Channel.UNLIMITED,
        enforceMonotonic: Boolean = false,
    ) {
        require(capacity == Channel.UNLIMITED || capacity >= 0) {
            "Buffer capacity must be non-negative or Channel.UNLIMITED, got $capacity"
        }
        var appendedCursor = -1L
        while (appendedCursor < 0L) {
            var waiter: CompletableDeferred<Unit>? = null
            mutex.withLock {
                failure?.let { throw it }
                check(!finished) { "Cannot append event to finished timeline" }
                if (enforceMonotonic) {
                    val floor = entries.lastOrNull()?.time ?: sealedThrough
                    check(eventTime >= floor) {
                        "Can't emit event $event because timeline monotony is broken ($eventTime < $floor)"
                    }
                    check(eventTime > completedThrough) {
                        "Can't emit event $event within completed interval ($eventTime <= $completedThrough)"
                    }
                }
                val limit = if (capacity == Channel.UNLIMITED) Int.MAX_VALUE else maxOf(capacity, 1)
                if (entries.size < limit) {
                    appendedCursor = nextCursor++
                    entries.addLast(Entry(eventTime, event))
                    _lastEvent.value = event
                    notifyChangedLocked()
                } else {
                    waiter = changed
                }
            }
            waiter?.await()
        }
        if (capacity == 0) {
            while (true) {
                var waiter: CompletableDeferred<Unit>? = null
                val done = mutex.withLock {
                    failure?.let { throw it }
                    if (firstCursor > appendedCursor || finished) true
                    else {
                        waiter = changed
                        false
                    }
                }
                if (done) break
                waiter!!.await()
            }
        }
    }

    suspend fun nextFor(readerId: Long, upTo: Instant): PollResult<E> {
        while (true) {
            var waiter: CompletableDeferred<Unit>? = null
            val result: PollResult<E>? = mutex.withLock {
                failure?.let { throw it }
                val cursor = readers[readerId] ?: return@withLock PollResult.Done
                if (cursor < nextCursor) {
                    val entry = entries[(cursor - firstCursor).toInt()]
                    if (entry.time <= upTo) {
                        readers[readerId] = cursor + 1
                        if (entry.time > sealedThrough) sealedThrough = entry.time
                        evictLocked()
                        notifyChangedLocked()
                        return@withLock PollResult.Event(entry.event, entry.time)
                    } else {
                        if (upTo > sealedThrough) {
                            sealedThrough = upTo
                            notifyChangedLocked()
                        }
                        return@withLock PollResult.Done
                    }
                }
                if (finished || completedThrough >= upTo) {
                    if (upTo > sealedThrough) {
                        sealedThrough = upTo
                        notifyChangedLocked()
                    }
                    return@withLock PollResult.Done
                }
                waiter = changed
                null
            }
            if (result != null) return result
            waiter!!.await()
        }
    }

    suspend fun completeThrough(upTo: Instant) {
        mutex.withLock {
            if (upTo > completedThrough) {
                completedThrough = upTo
                notifyChangedLocked()
            }
        }
    }

    suspend fun finish() {
        mutex.withLock {
            if (!finished) {
                finished = true
                notifyChangedLocked()
            }
        }
    }

    suspend fun fail(cause: Throwable) {
        mutex.withLock {
            if (failure == null) {
                failure = cause
                notifyChangedLocked()
            }
        }
    }

    suspend fun truncateForInterrupt(newStartTime: Instant) {
        mutex.withLock {
            check(newStartTime >= sealedThrough) {
                "Can't interrupt timeline at $newStartTime before sealed time $sealedThrough"
            }
            val minKeepCursor = readers.values.maxOrNull() ?: firstCursor
            var removed = false
            while (nextCursor > minKeepCursor && entries.isNotEmpty() && entries.last().time > sealedThrough) {
                entries.removeLast()
                nextCursor--
                removed = true
            }
            if (removed) {
                _lastEvent.value = entries.lastOrNull()?.event
            }
            if (completedThrough > sealedThrough) completedThrough = sealedThrough
            finished = false
            notifyChangedLocked()
        }
    }
}
