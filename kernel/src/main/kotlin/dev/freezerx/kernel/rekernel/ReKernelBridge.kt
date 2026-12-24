package dev.freezerx.kernel.rekernel

import dev.freezerx.kernel.KernelBridge
import dev.freezerx.kernel.KernelEvent
import dev.freezerx.kernel.KernelScope
import dev.freezerx.kernel.KernelState
import dev.freezerx.kernel.netlink.NetlinkCodec
import dev.freezerx.kernel.netlink.NetlinkSocket
import dev.freezerx.kernel.netlink.OsNetlinkSocket
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Receives wake-up events from a ReKernel-style kernel patch over generic netlink.
 *
 * The bridge runs one thread. It resolves the family by name, joins the "events" multicast
 * group and then blocks in receive until an event arrives or the socket is closed. If the
 * connection fails it retries with a fixed pause; if the kernel has no such family it stops
 * for good, because retrying cannot help.
 *
 * TODO(handoff): automatic re-resolution. The family id changes if the kernel module is
 * unloaded and reloaded; this bridge only re-resolves after a connection error, which covers
 * that case only if the socket reports one. Verify on a device.
 */
class ReKernelBridge(
    private val socketFactory: () -> NetlinkSocket = { OsNetlinkSocket() },
    private val retryDelayMs: Long = 5_000,
    private val resolveTimeoutMs: Int = 2_000,
) : KernelBridge {
    override val type: String = "rekernel"

    @Volatile
    override var state: KernelState = KernelState.IDLE
        private set

    @Volatile
    override var detail: String = "not started"
        private set

    @Volatile
    private var family: ReKernelProtocol.Family? = null

    @Volatile
    private var socket: NetlinkSocket? = null

    private var thread: Thread? = null
    private var scope: KernelScope? = null

    @Volatile
    private var stopped = true

    private val sequence = AtomicInteger()

    /** Coalesces rapid non-critical BinderWake events per targetUid to avoid flooding the engine thread. */
    private val lastWakeByUid = HashMap<Int, Long>()

    override fun start(scope: KernelScope) {
        this.scope = scope
        stopped = false
        if (thread?.isAlive == true) return
        thread = Thread({ runLoop() }, "freezerx-kernel").apply { isDaemon = true; start() }
    }

    override fun stop() {
        stopped = true
        socket?.close()
        thread?.join(1_000)
        thread = null
        if (state != KernelState.UNSUPPORTED) setState(KernelState.STOPPED, "stopped")
    }

    override fun monitorNetwork(uid: Int, enable: Boolean): Boolean {
        val id = family?.id ?: return false
        val active = socket ?: return false
        return try {
            active.send(ReKernelProtocol.monitorNetwork(id, uid, enable, sequence.incrementAndGet()))
            true
        } catch (t: Throwable) {
            scope?.log?.warn(TAG, "cannot ${if (enable) "start" else "stop"} network monitoring for uid $uid", t)
            false
        }
    }

    private fun runLoop() {
        while (!stopped) {
            try {
                connect()
                return
            } catch (t: Throwable) {
                if (stopped) break
                scope?.log?.warn(TAG, "connection failed: $t")
                setState(KernelState.ERROR, t.message ?: t.javaClass.simpleName)
                try {
                    Thread.sleep(retryDelayMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    /** Resolves the family, registers the default rules and then receives until stopped. */
    private fun connect() {
        setState(KernelState.CONNECTING, "resolving ${ReKernelProtocol.FAMILY_NAME}")
        val active = socketFactory()
        try {
            val resolved = resolveFamily(active) ?: run {
                active.close()
                setState(KernelState.UNSUPPORTED, "no ${ReKernelProtocol.FAMILY_NAME} family in this kernel")
                return
            }
            active.setReceiveTimeoutMs(0)
            if (resolved.multicastGroupId != 0) active.joinMulticastGroup(resolved.multicastGroupId)
            family = resolved
            socket = active
            registerDefaultAsyncRules(active, resolved.id)
            setState(KernelState.CONNECTED, "family ${resolved.id}, events group ${resolved.multicastGroupId}")
            listen(active, resolved.id)
        } finally {
            active.close()
            socket = null
        }
    }

    private fun resolveFamily(active: NetlinkSocket): ReKernelProtocol.Family? {
        active.setReceiveTimeoutMs(resolveTimeoutMs)
        active.send(ReKernelProtocol.familyRequest(sequence.incrementAndGet()))
        val buffer = ByteArray(BUFFER_SIZE)
        // The reply may be split over several messages; keep reading until the family is known.
        repeat(MAX_CONTROL_MESSAGES) {
            val length = active.receive(buffer)
            if (length <= 0) return null
            val messages = NetlinkCodec.decode(buffer, length)
            if (ReKernelProtocol.isError(messages)) return null
            ReKernelProtocol.parseFamily(messages)?.let { return it }
        }
        return null
    }

    /**
     * Tells the kernel not to wake frozen apps for the two high-volume one-way interfaces the
     * system uses to push state into every app. Without this, a frozen app would be woken
     * constantly by window and process callbacks. Failures are logged and ignored.
     */
    private fun registerDefaultAsyncRules(active: NetlinkSocket, familyId: Int) {
        for (iface in SKIP_ASYNC_INTERFACES) {
            try {
                active.send(
                    ReKernelProtocol.addFreeAsync(familyId, iface, -1, ReKernelProtocol.AsyncMode.SKIP, sequence.incrementAndGet()),
                )
            } catch (t: Throwable) {
                scope?.log?.warn(TAG, "cannot register async rule for $iface", t)
            }
        }
    }

    private fun listen(active: NetlinkSocket, familyId: Int) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (!stopped) {
            val length = active.receive(buffer)
            if (length <= 0) {
                if (!stopped) throw IOException("netlink socket closed")
                return
            }
            for (message in NetlinkCodec.decode(buffer, length)) {
                if (message.messageType == NetlinkCodec.NLMSG_ERROR) continue
                val event = try {
                    ReKernelProtocol.parseEvent(message, familyId)
                } catch (t: Throwable) {
                    scope?.log?.warn(TAG, "malformed event ignored", t)
                    null
                } ?: continue
                if (event is KernelEvent.BinderWake && !event.isBufferFull) {
                    val now = System.currentTimeMillis()
                    val prev = lastWakeByUid[event.targetUid]
                    if (prev != null && now - prev < WAKE_COALESCE_MS) continue
                    lastWakeByUid[event.targetUid] = now
                    if (lastWakeByUid.size > 512) lastWakeByUid.entries.removeIf { now - it.value > WAKE_COALESCE_MS * 4 }
                }
                // A kernel event must never be able to crash the receive loop through a listener.
                try {
                    scope?.onEvent(event)
                } catch (t: Throwable) {
                    scope?.log?.warn(TAG, "event listener failed for $event", t)
                }
            }
        }
    }

    private fun setState(state: KernelState, detail: String) {
        this.state = state
        this.detail = detail
        scope?.onStateChanged(this)
    }

    companion object {
        private const val TAG = "kernel"
        private const val BUFFER_SIZE = 8192
        private const val MAX_CONTROL_MESSAGES = 8
        private const val WAKE_COALESCE_MS = 500L

        /** One-way interfaces from system_server to every app that must not wake a frozen app. */
        val SKIP_ASYNC_INTERFACES = listOf("android.view.IWindow", "android.app.IApplicationThread")
    }
}
