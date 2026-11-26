package io.github.iamr0s.carvex.sessioncore

import io.github.iamr0s.carvex.carplay.core.IapCommand
import io.github.iamr0s.carvex.carplay.core.NavigationGuidance

/**
 * Identity state for one accepted control-link generation/epoch. Construct only
 * after local 1D02 send success. This is not an authentication/trust assertion.
 * The owner must invalidate this object when its control link closes or degrades.
 */
class AcceptedIdentification(val generation: Int, val epoch: Long, initial: IdentifyInfo) {
    private var active = true
    @Volatile var info: IdentifyInfo = initial
        private set

    // Updates cannot widen or shrink the initially accepted message declarations.
    val capabilities = CapabilityRegistry(
        receivedByAccessory = initial.accessoryReceives.toSet(),
        sentByAccessory = initial.accessorySends.toSet(),
        transportComponents = initial.components.map { it.kind.carrier }.toSet(),
        componentCapabilities = initial.componentCapabilities,
        networkHandoff = initial.networkHandoff,
    )
    private val navigationSupported = NavigationGuidance.featureReady(
        initial.accessorySends.map { it.value }.toSet(), initial.accessoryReceives.map { it.value }.toSet())
    @Volatile var navigation: NavigationGuidance.Start? = null
        private set

    /** Carry an early subscription from this projection's Bluetooth leg only after runtime identification. */
    @Synchronized internal fun adoptNavigation(early: NavigationGuidance.Start?) {
        if (active && navigationSupported) navigation = early
    }

    @Synchronized internal fun sendNavigation(expected: NavigationGuidance.Start, id: Int, send: () -> Boolean): Boolean =
        active && expected === navigation && capabilities.canSend(MessageId(id ushr 8, id and 255)) && send()

    /** Retain the last diagnostic snapshot, but reject all subsequent dispatches. */
    @Synchronized
    fun invalidate() {
        active = false
        navigation = null
    }

    @Synchronized
    fun requireCurrent(currentGeneration: Int, currentEpoch: Long) {
        check(active) { "iAP identification session is no longer active" }
        check(currentGeneration == generation && currentEpoch == epoch) {
            "iAP identification link generation/epoch changed"
        }
    }

    /** Both post-bootstrap and runtime control dispatch through the current link's accepted state. */
    @Synchronized
    fun handle(command: IapCommand, currentGeneration: Int, currentEpoch: Long,
               log: (String) -> Unit): Boolean {
        requireCurrent(currentGeneration,currentEpoch)
        when (command.id) {
            0x5200, 0x5203 -> {
                val start = command.id == 0x5200
                val name = if (start) "start" else "stop"
                val fields = command.fields
                if (!navigationSupported) log("navigation $name rejected: feature 17 required message group incomplete")
                else if (fields == null) log("navigation $name rejected: missing fields")
                else if (start) {
                    val parsed = NavigationGuidance.parseStart(fields)
                    if (parsed == null) log("navigation start rejected: malformed fields")
                    else { navigation = parsed; log("navigation start components=${parsed.components} mask=${parsed.mask}") }
                } else {
                    val ids = NavigationGuidance.parseStop(fields)
                    if (ids == null) log("navigation stop rejected: malformed fields")
                    else { navigation = null; log("navigation stop components=$ids") }
                }
            }
            0x1d01 -> log("iAP 1d01 ignored: identification already accepted")
            0x1d05 -> log("iAP 1d05 ignored: identification already accepted")
            0x1d06 -> {
                val fields = command.fields
                if (fields == null) {
                    log("1d06 identification update ignored: no TLV fields")
                } else {
                    val updated = try {
                        IapIdentificationUpdate.apply(info, fields)
                    } catch (error: IdentificationParameterException) {
                        log("1d06 identification update dropped parameter=" + error.parameterId)
                        return true
                    }
                    info = updated
                    log("INFO 1d06 update identityFields=" +
                        fields.ordered.map { it.first }.filter { it in 0..5 }.distinct() +
                        " declarations unchanged")
                }
            }
            else -> return false
        }
        return true
    }
}
