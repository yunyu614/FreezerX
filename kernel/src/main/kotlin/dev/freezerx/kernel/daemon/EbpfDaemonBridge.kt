package dev.freezerx.kernel.daemon

import android.net.LocalSocket
import android.net.LocalSocketAddress
import dev.freezerx.kernel.KernelBridge
import dev.freezerx.kernel.KernelEvent
import dev.freezerx.kernel.KernelScope
import dev.freezerx.kernel.KernelState
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.File

/**
 * Connects to the optional userspace eBPF daemon (shipped in `magisk-addon/`) over a Unix
 * domain socket.
 *
 * When a device has no ReKernel kernel patch, the root eBPF daemon attaches to
 * `tracepoint/binder/binder_transaction`, immediately unfreezes the target pid's cgroup on a
 * synchronous binder transaction, and sends `THAW <target_pid> <from_pid> <code> <oneway>`
 * over the socket so the engine can schedule refreeze.
 */
class EbpfDaemonBridge(
    private val socketPaths: List<String> = DEFAULT_SOCKET_PATHS,
    private val retryDelayMs: Long = 5_000,
) : KernelBridge {
    override val type: String = "ebpf-daemon"

    @Volatile
    override var state: KernelState = KernelState.IDLE
        private set

    @Volatile
    override var detail: String = "not started"
        private set

    @Volatile
    private var stopped = true

    @Volatile
    private var socket: LocalSocket? = null

    @Volatile
    private var writer: BufferedWriter? = null

    private val writeLock = Any()
    private var thread: Thread? = null
    private var scope: KernelScope? = null

    override fun start(scope: KernelScope) {
        this.scope = scope
        stopped = false
        if (thread?.isAlive == true) return
        thread = Thread({ runLoop() }, "freezerx-ebpf-daemon").apply { isDaemon = true; start() }
    }

    override fun stop() {
        stopped = true
        runCatching { socket?.close() }
        thread?.join(1_000)
        thread = null
        if (state != KernelState.UNSUPPORTED) setState(KernelState.STOPPED, "stopped")
    }

    override fun notifyProcessFrozen(pid: Int, frozen: Boolean): Boolean {
        val out = writer ?: return false
        val line = if (frozen) "FROZEN $pid\n" else "THAWED $pid\n"
        return synchronized(writeLock) {
            try {
                out.write(line)
                out.flush()
                true
            } catch (t: Throwable) {
                scope?.log?.debug(TAG, "failed to send '$line' to daemon: ${t.message}")
                false
            }
        }
    }

    private fun runLoop() {
        val waitDeadline = System.currentTimeMillis() + BOOT_WAIT_MS
        while (!stopped) {
            val path = socketPaths.firstOrNull { File(it).exists() }
            if (path == null) {
                if (System.currentTimeMillis() < waitDeadline) {
                    setState(KernelState.CONNECTING, "waiting for eBPF daemon socket")
                    try {
                        Thread.sleep(2_000)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }
                setState(KernelState.UNSUPPORTED, "eBPF daemon socket not found")
                return
            }
            try {
                connectAndRead(path)
            } catch (t: Throwable) {
                if (stopped) break
                setState(KernelState.ERROR, t.message ?: t.javaClass.simpleName)
                try {
                    Thread.sleep(retryDelayMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun connectAndRead(path: String) {
        setState(KernelState.CONNECTING, "connecting to $path")
        val sock = LocalSocket(LocalSocket.SOCKET_STREAM)
        try {
            sock.connect(LocalSocketAddress(path, LocalSocketAddress.Namespace.FILESYSTEM))
            socket = sock
            writer = BufferedWriter(OutputStreamWriter(sock.outputStream, Charsets.UTF_8))
            setState(KernelState.CONNECTED, "connected ($path)")
            BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8)).use { reader ->
                while (!stopped) {
                    val line = reader.readLine() ?: break
                    val event = parseLine(line) ?: continue
                    try {
                        scope?.onEvent(event)
                    } catch (t: Throwable) {
                        scope?.log?.warn(TAG, "daemon event listener failed", t)
                    }
                }
            }
        } finally {
            writer = null
            socket = null
            runCatching { sock.close() }
        }
    }

    private fun setState(newState: KernelState, newDetail: String) {
        state = newState
        detail = newDetail
        scope?.onStateChanged(this)
    }

    companion object {
        private const val TAG = "ebpf-daemon"
        private const val BOOT_WAIT_MS = 90_000L
        val DEFAULT_SOCKET_PATHS = listOf(
            "/dev/socket/freezerx/notify",
            "/dev/socket/freezerd/notify",
        )

        /** Parses `THAW <target_pid> <from_pid> <code> <oneway> [target_uid]` lines from the daemon. */
        internal fun parseLine(line: String): KernelEvent.BinderWake? {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 5 || parts[0] != "THAW") return null
            val targetPid = parts[1].toIntOrNull() ?: return null
            val fromPid = parts[2].toIntOrNull() ?: return null
            val code = parts[3].toIntOrNull() ?: return null
            val oneway = (parts[4].toIntOrNull() ?: 0) != 0
            val targetUid = parts.getOrNull(5)?.toIntOrNull() ?: readUidFromProc(targetPid) ?: -1
            if (targetUid < 0) return null
            return KernelEvent.BinderWake(
                type = KernelEvent.BinderWake.TYPE_TRANSACTION,
                oneway = oneway,
                fromPid = fromPid,
                fromUid = -1,
                targetPid = targetPid,
                targetUid = targetUid,
                transactionCode = code,
                rpcName = "",
            )
        }

        private fun readUidFromProc(pid: Int): Int? = runCatching {
            File("/proc/$pid/status").useLines { lines ->
                lines.firstOrNull { it.startsWith("Uid:") }
                    ?.removePrefix("Uid:")?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toIntOrNull()
            }
        }.getOrNull()
    }
}
