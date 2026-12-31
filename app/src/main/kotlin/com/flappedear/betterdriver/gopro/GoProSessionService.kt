package com.flappedear.betterdriver.gopro

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.flappedear.betterdriver.recorder.log.DebugLog

private const val Start = 1
private const val Stop = 2
private const val Finished = 3
private const val Utc = "utc"
private const val Nanos = "nanos"
private const val ReleaseTimeoutMs = 30_000L
private const val Tag = "GoProSession"

/**
 * Runs in the UI process to keep BLE isolated from recording. A distinct intent action per drive
 * gives each recorder binding its own binder and unbind callback, including on recorder death.
 */
class GoProSessionService : Service() {
    override fun onBind(intent: Intent): IBinder {
        val id = checkNotNull(intent.action)
        val owner = GoPros.get(this).sessions
        return Messenger(
            Handler(Looper.getMainLooper()) { message ->
                when (message.what) {
                    Start -> owner.start(id, message.data.getLong(Utc), message.data.getLong(Nanos))
                    Stop -> {
                        val reply = message.replyTo
                        owner.stop(id).invokeOnCompletion {
                            // Transport completion only. The actual shutter response is in GoProAck.
                            reply?.postMessage(Message.obtain(null, Finished))
                        }
                    }
                }
                true
            },
        ).binder
    }

    override fun onUnbind(intent: Intent): Boolean {
        intent.action?.let { GoPros.get(this).sessions.stop(it) }
        return false
    }
}

/** Main thread, one per recording. Hold the binding during the bounded STOP retry, never the writer. */
internal class GoProBinding(
    private val context: Context,
    private val id: String,
    private val utc: Long,
    private val nanos: Long,
) : ServiceConnection {
    private var bound = false
    private var stopping = false
    private var remote: Messenger? = null
    private val timeout = Runnable { release() }
    private val main = Handler(Looper.getMainLooper()) { msg ->
        if (msg.what == Finished) release()
        true
    }

    @Suppress("TooGenericExceptionCaught") // A denied camera binding must never end the recording.
    fun bind() {
        val intent = Intent(context, GoProSessionService::class.java).setAction(id)
        bound = try {
            context.bindService(intent, this, Context.BIND_AUTO_CREATE)
        } catch (e: RuntimeException) {
            DebugLog.w(Tag, "GoPro not bound", e)
            false
        }
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (!bound) return
        val to = Messenger(binder)
        remote = to
        if (stopping) {
            sendStop(to)
        } else {
            to.postMessage(Message.obtain(null, Start).apply {
                data.putLong(Utc, utc)
                data.putLong(Nanos, nanos)
            })
        }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        remote = null
    }

    fun stop() {
        if (!bound || stopping) return
        stopping = true
        main.postDelayed(timeout, ReleaseTimeoutMs)
        remote?.let(::sendStop)
    }

    private fun sendStop(to: Messenger) {
        to.postMessage(Message.obtain(null, Stop).apply { replyTo = Messenger(main) })
    }

    private fun release() {
        if (bound) context.unbindService(this)
        bound = false
        remote = null
        main.removeCallbacks(timeout)
    }

    companion object {
        const val Enabled = "gopro-enabled"
    }
}

private fun Messenger.postMessage(message: Message) {
    try {
        send(message)
    } catch (e: RemoteException) {
        DebugLog.w(Tag, "GoPro session connection lost", e)
    }
}
