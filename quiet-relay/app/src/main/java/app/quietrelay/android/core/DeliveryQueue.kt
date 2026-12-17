package app.quietrelay.android.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Serialise updates of one Android notification, not all unrelated notifications. */
internal class DeliveryQueue(private val scope: CoroutineScope, private val capacity: Int = 20) {
    private val jobs = mutableSetOf<Job>()
    private val tails = mutableMapOf<String, Job>()

    @Synchronized fun offer(key: String, action: suspend () -> Unit): Boolean {
        if (jobs.size >= capacity) return false
        val previous = tails[key]
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            action()
        }
        jobs.add(job)
        tails[key] = job
        job.invokeOnCompletion {
            synchronized(this) {
                jobs.remove(job)
                if (tails[key] === job) tails.remove(key)
            }
        }
        job.start()
        return true
    }

    @Synchronized fun cancel(): Int {
        val pending = jobs.toList()
        jobs.clear()
        tails.clear()
        pending.forEach { it.cancel() }
        return pending.size
    }
}
