package io.github.iamr0s.carvex.session

internal enum class HostMediaOrder {
    NONE, BEFORE_TRANSPORT, AFTER_RECEIVER;

    suspend fun beforeTransport(attach: suspend () -> Unit) {
        if (this == BEFORE_TRANSPORT) attach()
    }

    suspend fun <T> prepareReceiver(prepare: suspend () -> T, attach: suspend (T) -> Unit): T {
        val receiver = prepare()
        if (this == AFTER_RECEIVER) attach(receiver)
        return receiver
    }

    companion object {
        fun forEntry(fromHost: Boolean, hasLocalVideo: Boolean): HostMediaOrder = when {
            !fromHost -> NONE
            hasLocalVideo -> BEFORE_TRANSPORT
            else -> AFTER_RECEIVER
        }
    }
}
