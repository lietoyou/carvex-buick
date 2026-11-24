package io.github.iamr0s.carvex.host.vendor

/** Binding alone does not start a cast. Pair stop with the manager that received prepare. */
internal class CastRequestLifetime {
    @Volatile var closed = false
        private set
    private var preparing = false
    private var stop: (() -> Unit)? = null

    fun prepare(stopCast: () -> Unit, prepareCast: () -> Unit) {
        synchronized(this) {
            check(!closed && !preparing) { "Cannot prepare a closed or busy cast host" }
            preparing = true
            stop = stopCast
        }
        try {
            prepareCast()
        } finally {
            // A synchronous Binder call may have applied the request even if its reply failed.
            val action = synchronized(this) {
                preparing = false
                if (closed) takeStop() else null
            }
            action?.invoke()
        }
    }

    fun close(): Boolean {
        val action = synchronized(this) {
            if (closed) return false
            closed = true
            if (preparing) null else takeStop()
        }
        action?.invoke()
        return true
    }

    private fun takeStop() = stop.also { stop = null }
}
