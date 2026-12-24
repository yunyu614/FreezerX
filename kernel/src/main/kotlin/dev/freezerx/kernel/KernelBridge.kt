package dev.freezerx.kernel

import dev.freezerx.common.log.ModuleLogger
import dev.freezerx.common.runtime.KernelChannelStatus

/** An event reported by a kernel module that may require thawing an app. */
sealed interface KernelEvent {
    /** A binder transaction is on its way to a frozen process. */
    data class BinderWake(
        val type: Int,
        /** 0 for a synchronous transaction, in which the sender is blocked until it completes. */
        val oneway: Boolean,
        val fromPid: Int,
        val fromUid: Int,
        val targetPid: Int,
        val targetUid: Int,
        val transactionCode: Int,
        val rpcName: String,
    ) : KernelEvent {
        val isBufferFull: Boolean get() = type == BinderWake.TYPE_BUFFER_FULL

        companion object {
            const val TYPE_TRANSACTION = 1
            const val TYPE_REPLY = 2
            const val TYPE_BUFFER_FULL = 3
        }
    }

    /** A signal was delivered to a process; used to notice that a frozen process was killed. */
    data class Signal(val signal: Int, val destinationPid: Int) : KernelEvent

    /** A monitored app sent or received a network packet. */
    data class NetworkWake(val targetUid: Int) : KernelEvent
}

enum class KernelState {
    /** Not started. */
    IDLE,

    /** Trying to reach the kernel module. */
    CONNECTING,

    /** Receiving events. */
    CONNECTED,

    /** The kernel module is not present; nothing to do on this device. */
    UNSUPPORTED,

    /** The bridge could not start or lost its connection and will keep retrying. */
    ERROR,

    /** Stopped on purpose. */
    STOPPED,
}

/** What a bridge may report to the rest of the module. */
interface KernelScope {
    fun onEvent(event: KernelEvent)

    /** Called whenever [KernelBridge.state] or its description changes. */
    fun onStateChanged(bridge: KernelBridge)

    val log: ModuleLogger
}

/**
 * A source of kernel-side wake-up events. Implementations must be safe to start and stop
 * repeatedly and must never block the caller: [start] returns as soon as its thread is running.
 */
interface KernelBridge {
    /** Identifier shown in the UI, e.g. "rekernel". */
    val type: String

    val state: KernelState

    /** Short explanation of the current state, for the UI and the log. */
    val detail: String

    fun start(scope: KernelScope)

    fun stop()

    /** Asks the kernel to report network activity for a uid. Returns false if unsupported now. */
    fun monitorNetwork(uid: Int, enable: Boolean): Boolean = false

    /** Tells a userspace eBPF daemon whether a pid is currently frozen so it can filter binder tracepoints. */
    fun notifyProcessFrozen(pid: Int, frozen: Boolean): Boolean = false

    fun status(): KernelChannelStatus = KernelChannelStatus(type, state == KernelState.CONNECTED, state.name, detail)
}
