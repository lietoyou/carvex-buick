package io.github.iamr0s.carvex.sessioncore

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.TelephonyManager

/** Reports only device-wide call presence. No phone numbers or call audio are read. */
class PhoneCallMonitor(
    private val context: Context,
    private val changed: (active: Boolean, source: String) -> Unit,
) : AutoCloseable {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val telecom = context.getSystemService(TelecomManager::class.java)
    private var closed = false
    private var last: Boolean? = null
    private var registered = false
    private var removeModeListener: (() -> Unit)? = null
    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    @Synchronized fun start() {
        if (closed) return
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            val filter = IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            registered = runCatching {
                if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(changes, filter, Context.RECEIVER_EXPORTED)
                else context.registerReceiver(changes, filter)
            }.isSuccess
        }
        if (Build.VERSION.SDK_INT >= 31 && audio != null) {
            val listener = AudioManager.OnModeChangedListener { refresh() }
            if (runCatching { audio.addOnModeChangedListener(context.mainExecutor, listener) }.isSuccess) {
                removeModeListener = { audio.removeOnModeChangedListener(listener) }
            }
        }
        refresh()
    }

    @Synchronized fun refresh() {
        if (closed) return
        val managed = if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)
            runCatching { telecom?.isInCall }.getOrNull() else null
        val active = managed ?: runCatching { audio?.mode }.getOrNull()?.let {
            it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION
        }
            ?: return
        if (last == active) return
        last = active
        changed(active, if (managed != null) "telecom" else "audio-mode")
    }

    @Synchronized override fun close() {
        closed = true
        if (registered) runCatching { context.unregisterReceiver(changes) }
        registered = false
        removeModeListener?.let { runCatching(it) }
        removeModeListener = null
    }
}
