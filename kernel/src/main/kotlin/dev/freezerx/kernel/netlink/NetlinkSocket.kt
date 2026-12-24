package dev.freezerx.kernel.netlink

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructTimeval
import java.io.FileDescriptor
import java.io.IOException
import java.io.InterruptedIOException

/** A datagram socket for one generic-netlink family. Isolated behind an interface for tests. */
interface NetlinkSocket : AutoCloseable {
    /** Sends one message to the kernel. Throws when the message could not be sent. */
    fun send(data: ByteArray)

    /**
     * Waits for one message and copies it into [buffer]. Returns the number of bytes, or -1
     * when the socket has been closed or nothing arrived within the receive timeout.
     */
    fun receive(buffer: ByteArray): Int

    /** Subscribes to a multicast group of this family. */
    fun joinMulticastGroup(groupId: Int)

    /** Limits how long [receive] waits; 0 means wait forever. */
    fun setReceiveTimeoutMs(timeoutMs: Int)

    override fun close()
}

/**
 * Netlink socket built on the platform's `Os` calls, so no native library is needed.
 *
 * The socket is not bound: the kernel assigns a port id on first send, which is all a client
 * needs. Messages are sent with a null destination, meaning "to the kernel".
 *
 * TODO(handoff): verify on a device that system_server is allowed by SELinux to create an
 * AF_NETLINK/SOCK_DGRAM/NETLINK_GENERIC socket and to join a multicast group. If it is denied,
 * the bridge reports ERROR and the hub falls back to framework hooks; a sepolicy rule in the
 * Magisk add-on would then be the remedy.
 *
 * TODO(handoff): confirm that `Os.sendto` accepts a null address on Android 12–17 (it does on
 * recent releases, where null means "omit the address"); otherwise switch to a tiny JNI shim.
 */
class OsNetlinkSocket : NetlinkSocket {
    private val fd: FileDescriptor = Os.socket(AF_NETLINK, SOCK_DGRAM, NETLINK_GENERIC)

    override fun send(data: ByteArray) {
        try {
            Os.sendto(fd, data, 0, data.size, 0, null, 0)
        } catch (e: ErrnoException) {
            throw IOException("netlink send failed: ${e.message}", e)
        }
    }

    override fun receive(buffer: ByteArray): Int = try {
        Os.read(fd, buffer, 0, buffer.size)
    } catch (e: ErrnoException) {
        // EAGAIN and EWOULDBLOCK share the same value; the latter has no constant in OsConstants.
        if (e.errno == OsConstants.EAGAIN) -1 else throw IOException("netlink receive failed: ${e.message}", e)
    } catch (e: InterruptedIOException) {
        -1
    }

    override fun joinMulticastGroup(groupId: Int) {
        try {
            Os.setsockoptInt(fd, SOL_NETLINK, NETLINK_ADD_MEMBERSHIP, groupId)
        } catch (e: ErrnoException) {
            throw IOException("cannot join netlink group $groupId: ${e.message}", e)
        }
    }

    override fun setReceiveTimeoutMs(timeoutMs: Int) {
        try {
            Os.setsockoptTimeval(fd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVTIMEO, StructTimeval.fromMillis(timeoutMs.toLong()))
        } catch (e: ErrnoException) {
            throw IOException("cannot set netlink timeout: ${e.message}", e)
        }
    }

    override fun close() {
        try {
            Os.close(fd)
        } catch (_: ErrnoException) {
            // Already closed: nothing more to do.
        }
    }

    private companion object {
        // Values from the Linux UAPI headers; constant across architectures.
        const val AF_NETLINK = 16
        const val SOCK_DGRAM = 2
        const val NETLINK_GENERIC = 16
        const val SOL_NETLINK = 270
        const val NETLINK_ADD_MEMBERSHIP = 1
    }
}
