package io.github.iamr0s.carvex.carplay.core

import io.github.iamr0s.carvex.sessioncore.CapabilityRegistry

/** Runtime iAP2 accessory HID is independent of the AirPlay /info HID UUIDs. */
internal class IapTrackKeys(
    private val key: (String, Int, Boolean) -> Boolean,
    private val log: (String) -> Unit,
) {
    private class Component(val descriptor: ByteArray, val keys: HidMediaKeys, val state: HidKeyState = HidKeyState())
    private val components = mutableMapOf<Int, Component>()

    @Synchronized fun clear() = components.clear()

    @Synchronized fun receive(command: IapCommand, capabilities: CapabilityRegistry) {
        if (command.id != START && command.id != REPORT && command.id != STOP) return
        if (capabilities.sentByAccessory.none { it.value == command.id }) return
        val fields = command.fields ?: return
        try {
            val id = requireNotNull(fields[0])
            require(id.size == 2)
            val component = IapWire.u16(id, 0)
            when (command.id) {
                START -> register(component, fields)
                REPORT -> {
                    val device = components[component] ?: return
                    val usages = device.keys.decode(requireNotNull(fields[1]))
                    device.state.dispatch(null, "media", usages) { prefix, usage, down ->
                        val supported = usage in playbackUsages
                        val queued = supported && key(prefix, usage, down)
                        log("iAP media key component=$component usage=${usage.toString(16)} down=$down supported=$supported queued=$queued")
                        !supported || queued
                    }
                }
                STOP -> components.remove(component)
            }
        } catch (e: IllegalArgumentException) {
            log("Ignored malformed iAP track key message ${command.id.toString(16)}: ${e.message}")
        }
    }

    private fun register(id: Int, fields: IapFields) {
        // A bad replacement must not leave an old layout interpreting this component's reports.
        val old = components.remove(id)
        val descriptor = requireNotNull(fields[4])
        if (old != null && old.descriptor.contentEquals(descriptor)) {
            components[id] = old
            return
        }
        require(components.size < 32) { "Too many active input components" }
        components[id] = Component(descriptor.copyOf(), HidMediaKeys.parse(descriptor))
        log("iAP media keys registered component=$id")
    }

    private companion object {
        const val START = 0x6800
        const val REPORT = 0x6802
        const val STOP = 0x6803
        val playbackUsages = setOf(0xb0, 0xb1, 0xb5, 0xb6, 0xb7, 0xcd)
    }
}
