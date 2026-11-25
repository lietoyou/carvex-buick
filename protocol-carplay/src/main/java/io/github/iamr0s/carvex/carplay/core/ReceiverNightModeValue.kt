package io.github.iamr0s.carvex.carplay.core

/** A missing or malformed plist field is not a daytime reading. */
internal object ReceiverNightModeValue {
    fun read(value: Any?): Int? = when (value) {
        true -> 1
        false -> 0
        is Byte, is Short, is Int, is Long -> (value as Number).toLong()
            .takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
        is Float, is Double -> (value as Number).toDouble().let { n -> n.toInt().takeIf { it.toDouble()==n } }
        else -> null
    }

    fun command(command: Map<String, Any?>): Int? =
        read(command["nightMode"]) ?: read((command["params"] as? Map<*, *>)?.get("nightMode"))
}
