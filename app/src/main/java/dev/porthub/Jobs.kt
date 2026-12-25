package dev.porthub

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Progress of one long-running step (download, APK install, data copy). */
data class JobState(
    val label: String,
    val progress: Float? = null, // 0..1, null = indeterminate
    val message: String = "",
    val running: Boolean = true,
    val error: String? = null,
    /** Shows a Cancel button while running (see [Jobs.attach]). */
    val cancellable: Boolean = false,
    /** Stopping it now loses nothing: it can be paused. */
    val pausable: Boolean = false,
    /** Waiting for its turn, a connection or the charger, so it doesn't need the device awake. */
    val idle: Boolean = false,
)

class Jobs {
    private val _state = MutableStateFlow<Map<String, JobState>>(emptyMap())
    val state: StateFlow<Map<String, JobState>> = _state

    fun set(key: String, job: JobState) = _state.update { it + (key to job) }
    fun update(key: String, f: (JobState) -> JobState) =
        _state.update { m -> m[key]?.let { m + (key to f(it)) } ?: m }
    fun clear(key: String) = _state.update { it - key }
    fun isRunning(key: String) = _state.value[key]?.running == true
    fun anyRunning() = _state.value.values.any { it.running }

    private val handles = java.util.concurrent.ConcurrentHashMap<String, Job>()

    /** Lets [cancel] stop [job]; the handle is dropped when it finishes. */
    fun attach(key: String, job: Job) {
        handles[key] = job
        job.invokeOnCompletion { handles.remove(key, job) }
    }

    fun cancel(key: String) {
        handles[key]?.cancel()
    }
}
