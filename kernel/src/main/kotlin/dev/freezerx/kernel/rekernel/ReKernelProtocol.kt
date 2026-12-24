package dev.freezerx.kernel.rekernel

import dev.freezerx.kernel.KernelEvent
import dev.freezerx.kernel.netlink.NlAttr
import dev.freezerx.kernel.netlink.NlAttrs
import dev.freezerx.kernel.netlink.NetlinkCodec

/**
 * Wire format of the ReKernel generic-netlink family, as used by ReKernel-style kernel patches.
 *
 * Only the protocol is implemented here; nothing depends on a particular kernel build. The
 * numbers come from the published protocol: the family is resolved by name at run time, so a
 * kernel that assigns it a different id still works.
 */
object ReKernelProtocol {
    const val FAMILY_NAME = "rekernel_x2"
    const val MCAST_GROUP_NAME = "events"

    // Commands sent by user space.
    const val CMD_ADD_MONITOR_NET = 2
    const val CMD_DEL_MONITOR_NET = 3
    const val CMD_ADD_FREE_ASYNC = 4
    const val CMD_DEL_FREE_ASYNC = 5

    /** The only command the kernel sends to user space. */
    const val CMD_EVENT = 1

    // Attribute numbers in requests.
    private const val REQ_NET_UID = 40
    private const val REQ_FREE_ASYNC_IFACE = 42
    private const val REQ_FREE_ASYNC_CODE = 43
    private const val REQ_FREE_ASYNC_MODE = 41

    // Attribute numbers in events.
    private const val EV_ROOT = 1
    private const val EV_BINDER = 10
    private const val EV_SIGNAL = 20
    private const val EV_NETWORK = 30

    private fun NlAttr?.u32Or(default: Int) = this?.u32()?.toInt() ?: default

    /** How the kernel treats asynchronous transactions of a registered interface. */
    enum class AsyncMode(val value: Int) {
        /** Do not wake the target for transactions of this interface. */
        SKIP(1),

        /** Decide per transaction code. */
        BY_CODE(2),

        /** Decide by inspecting the transaction data. */
        BY_DATA(3),
    }

    /** Result of resolving the family: the ids the kernel assigned on this device. */
    data class Family(val id: Int, val multicastGroupId: Int)

    // ---- requests ------------------------------------------------------------------------------------------

    /** The standard CTRL_CMD_GETFAMILY request that asks for the family by name. */
    fun familyRequest(sequence: Int): ByteArray = NetlinkCodec.encode(
        messageType = GENL_ID_CTRL,
        command = CTRL_CMD_GETFAMILY,
        sequence = sequence,
        attributes = listOf(NlAttrs.string(CTRL_ATTR_FAMILY_NAME, FAMILY_NAME)),
    )

    fun monitorNetwork(familyId: Int, uid: Int, enable: Boolean, sequence: Int): ByteArray = NetlinkCodec.encode(
        messageType = familyId,
        command = if (enable) CMD_ADD_MONITOR_NET else CMD_DEL_MONITOR_NET,
        sequence = sequence,
        attributes = listOf(NlAttrs.u32(REQ_NET_UID, uid.toLong())),
    )

    fun addFreeAsync(familyId: Int, iface: String, code: Int, mode: AsyncMode, sequence: Int): ByteArray {
        require(iface.isNotBlank() && iface.length <= MAX_IFACE_LENGTH) { "invalid interface descriptor" }
        require(code >= -1) { "code must be a transaction code or -1 for any" }
        return NetlinkCodec.encode(
            messageType = familyId,
            command = CMD_ADD_FREE_ASYNC,
            sequence = sequence,
            attributes = listOf(
                NlAttrs.string(REQ_FREE_ASYNC_IFACE, iface),
                NlAttrs.u32(REQ_FREE_ASYNC_CODE, code.toLong()),
                NlAttrs.u8(REQ_FREE_ASYNC_MODE, mode.value),
            ),
        )
    }

    fun removeFreeAsync(familyId: Int, iface: String, code: Int, sequence: Int): ByteArray = NetlinkCodec.encode(
        messageType = familyId,
        command = CMD_DEL_FREE_ASYNC,
        sequence = sequence,
        attributes = listOf(
            NlAttrs.string(REQ_FREE_ASYNC_IFACE, iface),
            NlAttrs.u32(REQ_FREE_ASYNC_CODE, code.toLong()),
        ),
    )

    // ---- replies and events --------------------------------------------------------------------------------------

    /** Reads the family id and the id of the "events" multicast group from a GETFAMILY reply. */
    fun parseFamily(messages: List<dev.freezerx.kernel.netlink.NetlinkMessage>): Family? {
        val reply = messages.firstOrNull { it.messageType == GENL_ID_CTRL } ?: return null
        val id = reply.attr(CTRL_ATTR_FAMILY_ID)?.u32()?.toInt() ?: return null
        var group = 0
        reply.attr(CTRL_ATTR_MCAST_GROUPS)?.children()?.forEach { groupList ->
            groupList.children().let { entries ->
                val names = entries.filter { it.type == MCAST_GRP_NAME }.map { it.string() }
                val ids = entries.filter { it.type == MCAST_GRP_ID }
                val index = names.indexOf(MCAST_GROUP_NAME)
                if (index in ids.indices) group = ids[index].u32()?.toInt() ?: 0
            }
        }
        return Family(id, group)
    }

    /** True when the kernel answered with an error (for example because the family is unknown). */
    fun isError(messages: List<dev.freezerx.kernel.netlink.NetlinkMessage>): Boolean =
        messages.any { it.messageType == NetlinkCodec.NLMSG_ERROR }

    /** Converts one event message into a [KernelEvent], or null if it is not an event. */
    fun parseEvent(message: dev.freezerx.kernel.netlink.NetlinkMessage, familyId: Int): KernelEvent? {
        if (message.messageType != familyId || message.command != CMD_EVENT) return null
        val root = message.attr(EV_ROOT) ?: return null
        val sections = root.children()
        sections.firstOrNull { it.type == EV_BINDER }?.let { section ->
            val fields = section.children()
            fun f(type: Int) = fields.firstOrNull { it.type == type }
            return KernelEvent.BinderWake(
                type = f(11).u32Or(-1),
                oneway = f(12).u32Or(0) != 0,
                fromPid = f(13).u32Or(-1),
                fromUid = f(14).u32Or(-1),
                targetPid = f(15).u32Or(-1),
                targetUid = f(16).u32Or(-1),
                transactionCode = f(17).u32Or(-1),
                rpcName = f(18)?.string() ?: "",
            )
        }
        sections.firstOrNull { it.type == EV_SIGNAL }?.let { section ->
            val fields = section.children()
            return KernelEvent.Signal(
                signal = fields.firstOrNull { it.type == 21 }.u32Or(-1),
                destinationPid = fields.firstOrNull { it.type == 25 }.u32Or(-1),
            )
        }
        sections.firstOrNull { it.type == EV_NETWORK }?.let { section ->
            return KernelEvent.NetworkWake(section.children().firstOrNull { it.type == 32 }.u32Or(-1))
        }
        return null
    }

    /** Longest interface descriptor accepted in a request, including the terminating zero. */
    const val MAX_IFACE_LENGTH = 219

    // Generic-netlink control plane constants (linux/genetlink.h).
    private const val GENL_ID_CTRL = 0x10
    private const val CTRL_CMD_GETFAMILY = 3
    private const val CTRL_ATTR_FAMILY_ID = 1
    private const val CTRL_ATTR_FAMILY_NAME = 2
    private const val CTRL_ATTR_MCAST_GROUPS = 7
    private const val MCAST_GRP_NAME = 2
    private const val MCAST_GRP_ID = 3
}
