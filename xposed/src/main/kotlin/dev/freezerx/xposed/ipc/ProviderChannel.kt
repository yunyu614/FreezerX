package dev.freezerx.xposed.ipc

import android.content.Context
import android.net.Uri
import android.os.Bundle
import dev.freezerx.common.ipc.Ipc
import dev.freezerx.common.ipc.IpcEnvelope
import dev.freezerx.common.log.ModuleLogger
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The system_server side of the status channel: calls into the management app's provider.
 *
 * Every call runs on a single dedicated worker thread. Synchronous [call] waits at most
 * [timeoutMs]; fire-and-forget [postCoalesced] runs purely on the IPC thread and drops
 * overlapping calls so a hung management app can never stall the engine thread or build up
 * an unbounded backlog.
 */
class ProviderChannel(
    private val contextProvider: () -> Context?,
    private val log: ModuleLogger,
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "freezerx-ipc").apply { isDaemon = true }
    },
) {
    private val pushInFlight = AtomicBoolean(false)

    /** True when the system context is available. */
    val isReady: Boolean get() = contextProvider() != null

    /**
     * Performs one synchronous call. Returns the reply payload, or null when the app is not
     * installed, did not answer in time, or replied with an incompatible protocol version.
     */
    fun call(method: String, payload: String = "", timeoutMs: Long = DEFAULT_TIMEOUT_MS): String? {
        val app = contextProvider() ?: return null
        val future = worker.submit<String?> { invokeProvider(app, method, payload) }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            log.debug(TAG, "call $method timed out")
            null
        } catch (e: ExecutionException) {
            log.debug(TAG, "call $method failed: ${e.cause?.message ?: e.message}")
            null
        }
    }

    /**
     * Runs a non-blocking push batch on the IPC worker thread. If a previous push is still in
     * flight (e.g. the management app is slow or hung), the new push is skipped so the engine
     * thread never blocks and the worker queue never grows unbounded.
     */
    fun postCoalesced(block: (call: (String, String) -> String?) -> Unit): Boolean {
        val app = contextProvider() ?: return false
        if (!pushInFlight.compareAndSet(false, true)) return false
        worker.execute {
            try {
                block { method, payload -> invokeProvider(app, method, payload) }
            } catch (t: Throwable) {
                log.debug(TAG, "async ipc push failed: ${t.message}")
            } finally {
                pushInFlight.set(false)
            }
        }
        return true
    }

    private var lastErrorLogAt = 0L

    private fun invokeProvider(app: Context, method: String, payload: String): String? {
        return try {
            val request = Bundle().apply {
                putString(Ipc.KEY_ENVELOPE, Ipc.encode(IpcEnvelope(method = method, payload = payload)))
            }
            val reply = app.contentResolver.call(Uri.parse("content://${Ipc.AUTHORITY}"), method, null, request)
                ?: return null
            val raw = reply.getString(Ipc.KEY_ENVELOPE) ?: return null
            val envelope = Ipc.decode(raw).getOrNull() ?: return null
            if (!envelope.isCompatible) {
                log.warn(TAG, "management app speaks protocol ${envelope.version}, ignoring reply")
                return null
            }
            envelope.payload
        } catch (t: Throwable) {
            val now = System.currentTimeMillis()
            if (now - lastErrorLogAt >= 15_000L) {
                lastErrorLogAt = now
                log.warn(TAG, "provider call $method failed: ${t.javaClass.simpleName}: ${t.message}")
            }
            null
        }
    }

    private companion object {
        const val TAG = "ipc"
        const val DEFAULT_TIMEOUT_MS = 1_500L
    }
}
