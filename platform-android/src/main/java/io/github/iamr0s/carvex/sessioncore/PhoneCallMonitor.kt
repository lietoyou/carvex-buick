package io.github.iamr0s.carvex.sessioncore

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyManager

/**
 * Reports only device-wide call presence. No phone numbers or call audio are read.
 *
 * 判定口径与参考实现（CarPToCarL / CarPToCarWith-ICCOA `isCallMode`）一致：
 * `IN_CALL`、`IN_COMMUNICATION`、`RINGTONE` 都算通话通路被占用，而且只认"连续 2 秒同向"。
 * 两个理由都是实机踩出来的：
 *  - 微信/VoLTE 走 `MODE_IN_COMMUNICATION`，只认 `MODE_IN_CALL` 会整通漏判；
 *  - 通话建立/挂断的瞬间 mode 会抖几下（IN_CALL → NORMAL → IN_COMMUNICATION），
 *    不去抖会让上游反复拆流重建，正好和车机抢音频设备。
 */
class PhoneCallMonitor(
    private val context: Context,
    private val changed: (active: Boolean, source: String) -> Unit,
) : AutoCloseable {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val telecom = context.getSystemService(TelecomManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var last: Boolean? = null
    private var pending: Boolean? = null
    private var pendingSource = ""
    private var registered = false
    private var removeModeListener: (() -> Unit)? = null
    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }
    private val commit = Runnable { settle() }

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
        val mode = runCatching { audio?.mode }.getOrNull()
        val active = managed ?: (mode != null && isCallMode(mode)) ?: return
        if (last == active) {
            pending = null
            main.removeCallbacks(commit)
            return
        }
        if (pending == active) return
        pending = active
        pendingSource = if (managed != null) "telecom" else "audio-mode"
        main.removeCallbacks(commit)
        main.postDelayed(commit, SETTLE_MS)
    }

    /** Only a verdict that held for the whole settle window is published. */
    @Synchronized private fun settle() {
        if (closed) return
        val next = pending ?: return
        val source = pendingSource
        pending = null
        if (next == last) return
        last = next
        changed(next, source)
    }

    @Synchronized override fun close() {
        closed = true
        main.removeCallbacks(commit)
        if (registered) runCatching { context.unregisterReceiver(changes) }
        registered = false
        removeModeListener?.let { runCatching(it) }
        removeModeListener = null
    }

    private companion object {
        /** 参考实现同样用 2 s：短于它会把通话建立/挂断时的 mode 抖动当成两次通话。 */
        const val SETTLE_MS = 2_000L
        fun isCallMode(mode: Int) = when (mode) {
            AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_RINGTONE -> true
            else -> false
        }
    }
}
