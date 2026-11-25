package io.github.iamr0s.carvex.session

/** GL-thread clock. No blank startup frame, no callback-driven submits, no burst to repay a stall. */
internal class CanvasCadence(private val fps: Int) {
    init { require(fps in 1..1_000_000_000) }
    private var origin: Long? = null
    private var next = 0L

    fun start(now: Long): Boolean {
        if (origin != null) return false
        origin = now
        return true
    }

    private fun slot(now: Long) = (now - checkNotNull(origin)).coerceAtLeast(0) * fps / 1_000_000_000L
    private fun time(slot: Long) = checkNotNull(origin) + (slot * 1_000_000_000L + fps - 1) / fps

    fun due(now: Long): Long? {
        if (origin == null) return null
        val latest = slot(now)
        if (latest < next) return null
        next = latest + 1
        return time(latest)
    }

    fun delayMsAfterDraw(now: Long): Long {
        next = maxOf(next, slot(now) + 1)
        return (time(next) - now + 999_999L) / 1_000_000L
    }
}
