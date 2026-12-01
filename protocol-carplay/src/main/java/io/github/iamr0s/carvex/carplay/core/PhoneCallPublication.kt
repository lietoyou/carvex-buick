package io.github.iamr0s.carvex.carplay.core

/** Session-local delivery bookkeeping. The caller serializes updates with the mode writer. */
internal class PhoneCallPublication {
    private var lastEntity: Int? = null
    private var retryPending = false
    private var retryReady = false
    private var retryUsed = false

    fun needsUpdate(entity: Int) = entity != lastEntity || retryReady

    fun responded(entity: Int, accepted: Boolean, retryable: Boolean) {
        val changed = lastEntity != entity
        if (changed) retryUsed = false
        if (retryReady && !changed) retryUsed = true
        retryPending = !accepted && retryable && !retryUsed && (changed || retryPending)
        retryReady = false
        lastEntity = entity
    }

    fun receiverResponding(): Boolean {
        if (!retryPending) return false
        retryPending = false
        retryReady = true
        return true
    }
}
