package io.github.iamr0s.carvex.carplay

import java.io.IOException

/** Select one reachable socket. Discovery provides addressing and security metadata, not trust. */
internal suspend fun <M : Any, S> openPublishedControl(
    currentStart: Boolean,
    cached: M?,
    awaitPublication: suspend () -> Unit,
    resolve: suspend (waitForNew: Boolean) -> M?,
    connect: (metadata: M?, includeStart: Boolean) -> S,
): Pair<S, M?> {
    awaitPublication()
    if (cached != null) return connect(cached, currentStart) to cached
    if (currentStart) {
        val socket = try {
            connect(null, true)
        } catch (unreachable: IOException) {
            val found = resolve(true) ?: throw unreachable
            return connect(found, false) to found
        }
        // An observed TXT record (including a conflict) must not be discarded just
        // because TCP completed first. Do not wait for a service never advertised.
        return socket to resolve(false)
    }
    val found = resolve(true) ?: throw IOException("No receiver endpoint from discovery")
    return connect(found, false) to found
}
