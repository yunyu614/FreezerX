package dev.freezerx.kernel

import dev.freezerx.common.log.ModuleLogger
import dev.freezerx.common.runtime.KernelChannelStatus
import dev.freezerx.kernel.daemon.EbpfDaemonBridge
import dev.freezerx.kernel.rekernel.ReKernelBridge
import java.util.concurrent.atomic.AtomicReference

/** The stand-in used when no kernel module is available. It never reports events. */
class NoKernelBridge(override val detail: String) : KernelBridge {
    override val type = "none"
    override val state = KernelState.UNSUPPORTED
    override fun start(scope: KernelScope) = Unit
    override fun stop() = Unit
}

/**
 * Chooses the first kernel bridge that connects and reports its state to the UI.
 *
 * Selection runs on its own thread because connecting can block for seconds. Until a bridge is
 * connected the hub reports [KernelState.CONNECTING]; if none connects it reports the fixed
 * fallback so the UI can show a clear "no kernel module" state.
 */
class KernelHub(
    override val log: ModuleLogger,
    private val onKernelEvent: (KernelEvent) -> Unit,
    private val candidates: List<KernelBridge> = listOf(ReKernelBridge(), EbpfDaemonBridge()),
    private val selectionTimeoutMs: Long = 35_000,
) : KernelScope {

    private class Selection(val bridge: KernelBridge, val pending: Boolean)

    private val selection = AtomicReference(Selection(NoKernelBridge("connecting"), pending = true))

    val activeBridge: KernelBridge get() = selection.get().bridge

    fun start() {
        Thread({
            for (candidate in candidates) {
                try {
                    candidate.start(this)
                    waitFor(candidate)
                    if (candidate.state == KernelState.CONNECTED) {
                        selection.set(Selection(candidate, pending = false))
                        log.info(TAG, "kernel channel: ${candidate.type} (${candidate.detail})")
                        return@Thread
                    }
                    candidate.stop()
                } catch (t: Throwable) {
                    log.warn(TAG, "kernel bridge ${candidate.type} failed", t)
                }
            }
            selection.set(Selection(NoKernelBridge("no supported kernel module; relying on framework events"), pending = false))
            log.info(TAG, "kernel channel: none available")
        }, "freezerx-kernel-select").apply { isDaemon = true; start() }
    }

    fun stop() {
        for (candidate in candidates) {
            try {
                candidate.stop()
            } catch (t: Throwable) {
                log.warn(TAG, "cannot stop kernel bridge ${candidate.type}", t)
            }
        }
    }

    fun status(): KernelChannelStatus {
        val current = selection.get()
        val bridge = current.bridge
        return if (current.pending) {
            KernelChannelStatus(bridge.type, false, KernelState.CONNECTING.name, "connecting")
        } else {
            bridge.status()
        }
    }

    override fun onEvent(event: KernelEvent) = onKernelEvent(event)

    override fun onStateChanged(bridge: KernelBridge) {
        log.debug(TAG, "kernel channel ${bridge.type}: ${bridge.state} (${bridge.detail})")
    }

    private fun waitFor(bridge: KernelBridge) {
        val deadline = System.currentTimeMillis() + selectionTimeoutMs
        while (System.currentTimeMillis() < deadline &&
            (bridge.state == KernelState.IDLE || bridge.state == KernelState.CONNECTING)
        ) {
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private companion object {
        const val TAG = "kernel"
    }
}
