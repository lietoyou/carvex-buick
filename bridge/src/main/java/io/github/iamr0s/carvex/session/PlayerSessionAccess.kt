package io.github.iamr0s.carvex.session

internal interface PlayerSubscription : AutoCloseable {
    fun snapshot()
}

/** The notification-listener binding is a wake-up hint, not the media session grant. */
internal class PlayerSessionAccess(
    private val subscribe: () -> PlayerSubscription,
    private val requestRebind: () -> Unit,
    private val unavailable: () -> Unit,
    private val log: (String) -> Unit,
) : AutoCloseable {
    private var subscription: PlayerSubscription? = null
    private var requested = false
    private var readable: Boolean? = null
    private var lastStatus: String? = null

    fun check(granted: Boolean, bound: Boolean): Long {
        if (!granted || bound) requested = false
        if (!granted) {
            inaccessible()
            status("grant=off listener=$bound")
            return 3_000
        }
        if (!bound && !requested) {
            requested = true
            try {
                requestRebind()
                log("Artwork MediaSession listener rebind requested")
            } catch (_: SecurityException) {
                log("Artwork MediaSession listener rebind denied")
            }
        }
        return try {
            val current = subscription ?: subscribe().also { subscription = it }
            current.snapshot()
            readable = true
            status("grant=on listener=$bound query=active")
            15_000
        } catch (_: SecurityException) {
            inaccessible()
            status("grant=on listener=$bound query=denied retry=true")
            3_000
        }
    }

    private fun inaccessible() {
        close()
        if (readable != false) unavailable()
        readable = false
    }

    private fun status(value: String) {
        if (lastStatus != value) log("Artwork MediaSession access $value")
        lastStatus = value
    }

    override fun close() {
        subscription?.close()
        subscription = null
    }
}
