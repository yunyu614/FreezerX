package dev.freezerx.kernel.netlink

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One netlink attribute. [type] excludes the nested flag; [payload] excludes padding. */
class NlAttr(val type: Int, val payload: ByteArray, private val nestedFlag: Boolean) {
    val isNested: Boolean get() = nestedFlag

    fun u32(): Long? = if (payload.size == 4) {
        ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
    } else {
        null
    }

    fun u8(): Int? = payload.firstOrNull()?.toInt()?.and(0xFF)

    /** Zero-terminated UTF-8 text, as used for interface descriptors and family names. */
    fun string(): String {
        val end = payload.indexOf(0).let { if (it < 0) payload.size else it }
        return String(payload, 0, end, Charsets.UTF_8)
    }

    /** Attributes contained in a nested attribute. Empty when this attribute is not nested. */
    fun children(): List<NlAttr> = NetlinkCodec.parseAttributes(payload)

    override fun toString(): String = "NlAttr(type=$type${if (nestedFlag) ",nested" else ""}, ${payload.size} bytes)"
}

/** One generic-netlink message: the fixed headers plus its attributes. */
class NetlinkMessage(
    /** nlmsg_type: a family id for family messages, or a NETLINK constant for control replies. */
    val messageType: Int,
    val flags: Int,
    val sequence: Int,
    /** genlmsghdr.cmd, or -1 for messages without a generic-netlink header. */
    val command: Int,
    val attributes: List<NlAttr>,
) {
    fun attr(type: Int): NlAttr? = attributes.firstOrNull { it.type == type }
}

/**
 * Encodes and decodes the binary layout shared by all generic-netlink protocols
 * (nlmsghdr, genlmsghdr and nlattr). Pure Kotlin so it is unit-tested on the desktop.
 *
 * All integers are little-endian, as netlink requires.
 */
object NetlinkCodec {
    const val NLMSG_ERROR = 0x2
    const val NLMSG_DONE = 0x3
    const val NLM_F_REQUEST = 0x1
    const val NLA_F_NESTED = 0x8000
    const val ALIGNMENT = 4

    private const val NLMSG_HEADER = 16
    private const val GENL_HEADER = 4
    private const val NLATTR_HEADER = 4
    private const val NLA_TYPE_MASK = 0x3FFF

    /** Builds a request message with the given command and attributes. */
    fun encode(messageType: Int, command: Int, sequence: Int, attributes: List<NlAttr>): ByteArray {
        var size = NLMSG_HEADER + GENL_HEADER
        for (attribute in attributes) size += NLATTR_HEADER + align(attribute.payload.size)
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(size)
        buffer.putShort(messageType.toShort())
        buffer.putShort(NLM_F_REQUEST.toShort())
        buffer.putInt(sequence)
        buffer.putInt(0) // nlmsg_pid: the kernel fills in the sender's port id
        buffer.put(command.toByte())
        buffer.put(1.toByte()) // genlmsghdr.version
        buffer.putShort(0)
        for (attribute in attributes) {
            val type = attribute.type or if (attribute.isNested) NLA_F_NESTED else 0
            buffer.putShort((NLATTR_HEADER + attribute.payload.size).toShort())
            buffer.putShort(type.toShort())
            buffer.put(attribute.payload)
            buffer.put(ByteArray(pad(attribute.payload.size)))
        }
        return buffer.array()
    }

    /** Parses every complete message in [buffer], ignoring trailing bytes. */
    fun decode(buffer: ByteArray, length: Int = buffer.size): List<NetlinkMessage> {
        val messages = ArrayList<NetlinkMessage>()
        var offset = 0
        val view = ByteBuffer.wrap(buffer, 0, length).order(ByteOrder.LITTLE_ENDIAN)
        while (offset + NLMSG_HEADER <= length) {
            val size = view.getInt(offset)
            if (size < NLMSG_HEADER || offset + size > length) break
            val messageType = view.getShort(offset + 4).toInt() and 0xFFFF
            val flags = view.getShort(offset + 6).toInt() and 0xFFFF
            val sequence = view.getInt(offset + 8)
            val hasGenl = size >= NLMSG_HEADER + GENL_HEADER
            val command = if (hasGenl) view.get(offset + NLMSG_HEADER).toInt() and 0xFF else -1
            val attributes = if (hasGenl) {
                parseAttributes(buffer, offset + NLMSG_HEADER + GENL_HEADER, offset + size)
            } else {
                emptyList()
            }
            messages += NetlinkMessage(messageType, flags, sequence, command, attributes)
            offset += align(size)
        }
        return messages
    }

    fun parseAttributes(payload: ByteArray): List<NlAttr> = parseAttributes(payload, 0, payload.size)

    private fun parseAttributes(buffer: ByteArray, start: Int, end: Int): List<NlAttr> {
        val result = ArrayList<NlAttr>()
        val view = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
        var offset = start
        while (offset + NLATTR_HEADER <= end) {
            val length = view.getShort(offset).toInt() and 0xFFFF
            if (length < NLATTR_HEADER || offset + length > end) break
            val rawType = view.getShort(offset + 2).toInt() and 0xFFFF
            val payloadSize = length - NLATTR_HEADER
            val payload = buffer.copyOfRange(offset + NLATTR_HEADER, offset + NLATTR_HEADER + payloadSize)
            result += NlAttr(rawType and NLA_TYPE_MASK, payload, rawType and NLA_F_NESTED != 0)
            offset += align(length)
        }
        return result
    }

    private fun align(size: Int) = (size + ALIGNMENT - 1) / ALIGNMENT * ALIGNMENT

    private fun pad(size: Int) = align(size) - size
}

/** Helpers to build the attribute types the protocols use. */
object NlAttrs {
    fun u32(type: Int, value: Long) = NlAttr(type, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.toInt()).array(), false)

    fun u8(type: Int, value: Int) = NlAttr(type, byteArrayOf(value.toByte()), false)

    fun string(type: Int, value: String) = NlAttr(type, value.toByteArray(Charsets.UTF_8) + byteArrayOf(0), false)

    fun nested(type: Int, children: List<NlAttr>): NlAttr {
        var size = 0
        for (child in children) size += 4 + ((child.payload.size + 3) / 4 * 4)
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        for (child in children) {
            val padded = (child.payload.size + 3) / 4 * 4
            buffer.putShort((4 + child.payload.size).toShort())
            buffer.putShort((child.type or if (child.isNested) NetlinkCodec.NLA_F_NESTED else 0).toShort())
            buffer.put(child.payload)
            buffer.put(ByteArray(padded - child.payload.size))
        }
        return NlAttr(type, buffer.array(), true)
    }
}
