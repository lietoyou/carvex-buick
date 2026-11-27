package io.github.iamr0s.carvex.session

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.selects.select

// CarWith 4.0.21 prepareCast calls CarlifeAudioConfig.u(), which requires CarlifeProxy's
// Context. Binding the service does not set it. The native plugin start uses that Context.
internal suspend fun awaitNativeProjection(start: Deferred<Unit>, failed: Deferred<Throwable>) {
    select<Unit> {
        failed.onAwait { throw it }
        start.onAwait { }
    }
}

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
