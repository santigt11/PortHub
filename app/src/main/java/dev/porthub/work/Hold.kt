package dev.porthub.work

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Why downloads have to wait. */
enum class Hold(val message: String) {
    OFFLINE("Waiting for an internet connection"),
    MOBILE("Waiting for Wi-Fi"),
    BATTERY("Waiting until the device is charging: its battery is low");

    companion object {
        const val LOW = 10
        /** Above [LOW], so a battery around it doesn't stop and start a download. */
        const val ENOUGH = 15

        /** [percent]: the battery's charge, null when Android doesn't say. [was]: what held downloads until now. */
        fun of(online: Boolean, metered: Boolean, wifiOnly: Boolean, percent: Int?, charging: Boolean, was: Hold?): Hold? = when {
            percent != null && !charging && percent <= (if (was == BATTERY) ENOUGH - 1 else LOW) -> BATTERY
            !online -> OFFLINE
            metered && wifiOnly -> MOBILE
            else -> null
        }
    }
}

/**
 * Runs [work] while nothing holds it. A hold that lasts [grace] ms stops it, and it starts again once that's over; so
 * [work] has to carry on from what it already did. A failure is only passed on when nothing was holding: losing the
 * connection usually shows up as a failed request before Android reports it, which [settle] ms allow for.
 */
suspend fun <T> whileAllowed(hold: StateFlow<Hold?>, grace: Long = 5_000, settle: Long = 3_000, onHold: (Hold) -> Unit, work: suspend () -> T): T {
    while (true) {
        while (true) {
            val now = hold.value ?: break
            onHold(now)
            hold.first { it != now }
        }
        var stopped = false
        try {
            return coroutineScope {
                val all = this
                val watch = launch(start = CoroutineStart.UNDISPATCHED) {
                    while (true) {
                        hold.first { it != null }
                        if (withTimeoutOrNull(grace) { hold.first { it == null }; true } == null) {
                            stopped = true
                            all.cancel(CancellationException("Held"))
                        }
                    }
                }
                work().also { watch.cancel() }
            }
        } catch (t: Throwable) {
            // The player's own Cancel or Pause ends it whatever the network does.
            currentCoroutineContext().ensureActive()
            if (stopped) continue
            if (hold.value == null) delay(settle)
            if (hold.value == null) throw t
        }
    }
}
