package dev.porthub.work

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach

/** Lets [limit] pieces of work run at a time. The others wait and go in the order they asked, or by the `since` they give. */
class Turns(limit: Int) {
    /** How many are ahead of this one; [GO] once it may run. */
    private class Ticket(val since: Long) { val ahead = MutableStateFlow(0) }

    private val waiting = ArrayDeque<Ticket>()
    private var running = 0

    var limit: Int = limit.coerceAtLeast(1)
        @Synchronized set(value) { field = value.coerceAtLeast(1); next() }

    /** Runs [work] when it's its turn. [since]: smaller goes first among those waiting. [onWait] gets how many wait ahead of it, and again when that changes. */
    suspend fun <T> take(onWait: (Int) -> Unit = {}, since: Long = 0, work: suspend () -> T): T {
        val ticket = Ticket(since)
        join(ticket)
        try {
            ticket.ahead.onEach { if (it != GO) onWait(it) }.first { it == GO }
            return work()
        } finally {
            leave(ticket)
        }
    }

    @Synchronized private fun join(ticket: Ticket) {
        waiting.add(waiting.indexOfFirst { it.since > ticket.since }.let { if (it < 0) waiting.size else it }, ticket)
        next()
    }

    @Synchronized private fun leave(ticket: Ticket) {
        if (!waiting.remove(ticket)) running--
        next()
    }

    private fun next() {
        while (running < limit) {
            val ticket = waiting.removeFirstOrNull() ?: break
            running++
            ticket.ahead.value = GO
        }
        waiting.forEachIndexed { i, t -> t.ahead.value = i }
    }

    private companion object { const val GO = -1 }
}
