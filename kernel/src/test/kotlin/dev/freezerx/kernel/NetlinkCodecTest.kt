package dev.freezerx.kernel

import dev.freezerx.kernel.netlink.NlAttrs
import dev.freezerx.kernel.netlink.NetlinkCodec
import dev.freezerx.kernel.rekernel.ReKernelProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetlinkCodecTest {

    @Test
    fun `request round-trips its headers and attributes`() {
        val bytes = NetlinkCodec.encode(0x1D, 4, 77, listOf(NlAttrs.string(42, "a.b.C"), NlAttrs.u32(43, -1L), NlAttrs.u8(41, 1)))
        val message = NetlinkCodec.decode(bytes).single()
        assertEquals(0x1D, message.messageType)
        assertEquals(NetlinkCodec.NLM_F_REQUEST, message.flags)
        assertEquals(77, message.sequence)
        assertEquals(4, message.command)
        assertEquals("a.b.C", message.attr(42)?.string())
        // A transaction code of -1 is stored as an unsigned 32-bit value, i.e. all bits set.
        assertEquals(0xFFFFFFFFL, message.attr(43)?.u32())
        assertEquals(1, message.attr(41)?.u8())
    }

    @Test
    fun `several messages in one datagram are all decoded`() {
        val first = NetlinkCodec.encode(0x10, 3, 1, emptyList())
        val second = NetlinkCodec.encode(0x1D, 1, 2, listOf(NlAttrs.u32(11, 9)))
        val joined = first + second
        val messages = NetlinkCodec.decode(joined)
        assertEquals(2, messages.size)
        assertEquals(3, messages[0].command)
        assertEquals(9L, messages[1].attr(11)?.u32())
    }

    @Test
    fun `truncated input yields only complete messages`() {
        val bytes = NetlinkCodec.encode(0x10, 3, 1, listOf(NlAttrs.string(2, "rekernel_x2")))
        assertTrue(NetlinkCodec.decode(bytes, 10).isEmpty())
        assertTrue(NetlinkCodec.decode(bytes, bytes.size - 1).isEmpty())
    }
}

class ReKernelProtocolTest {

    @Test
    fun `family request matches the published layout`() {
        val bytes = ReKernelProtocol.familyRequest(1234)
        assertEquals(36, bytes.size)
        val view = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36, view.getInt(0))
        assertEquals(0x10, view.getShort(4).toInt())
        assertEquals(1, view.getShort(6).toInt())
        assertEquals(1234, view.getInt(8))
        assertEquals(0, view.getInt(12))
        assertEquals(3, bytes[16].toInt())
        assertEquals(1, bytes[17].toInt())
        assertEquals(16, view.getShort(20).toInt())
        assertEquals(2, view.getShort(22).toInt())
        assertEquals("rekernel_x2", NetlinkCodec.decode(bytes).single().attr(2)?.string())
    }

    @Test
    fun `family reply yields the family id and the events group id`() {
        val reply = NetlinkCodec.encode(
            0x10, 1, 1,
            listOf(
                NlAttrs.string(2, "rekernel_x2"),
                NlAttrs.u32(1, 0x1D),
                NlAttrs.nested(
                    7,
                    listOf(
                        NlAttrs.nested(1, listOf(NlAttrs.string(2, "rekernel_x2"), NlAttrs.u32(3, 0))),
                        NlAttrs.nested(1, listOf(NlAttrs.string(2, "events"), NlAttrs.u32(3, 5))),
                    ),
                ),
            ),
        )
        val family = ReKernelProtocol.parseFamily(NetlinkCodec.decode(reply))
        assertEquals(ReKernelProtocol.Family(0x1D, 5), family)
    }

    @Test
    fun `binder event is decoded field by field`() {
        val binder = NlAttrs.nested(
            10,
            listOf(
                NlAttrs.u32(11, 1), NlAttrs.u32(12, 0), NlAttrs.u32(13, 300), NlAttrs.u32(14, 1000),
                NlAttrs.u32(15, 501), NlAttrs.u32(16, 10151), NlAttrs.u32(17, 29),
                NlAttrs.string(18, "android.app.IApplicationThread"),
            ),
        )
        val event = eventMessage(listOf(NlAttrs.nested(1, listOf(binder))))
        val wake = ReKernelProtocol.parseEvent(NetlinkCodec.decode(event).single(), FAMILY) as KernelEvent.BinderWake
        assertEquals(KernelEvent.BinderWake.TYPE_TRANSACTION, wake.type)
        assertFalse(wake.oneway)
        assertEquals(300, wake.fromPid)
        assertEquals(1000, wake.fromUid)
        assertEquals(501, wake.targetPid)
        assertEquals(10151, wake.targetUid)
        assertEquals(29, wake.transactionCode)
        assertEquals("android.app.IApplicationThread", wake.rpcName)
        assertFalse(wake.isBufferFull)
    }

    @Test
    fun `signal and network events are decoded and other messages are ignored`() {
        val signal = eventMessage(listOf(NlAttrs.nested(1, listOf(NlAttrs.nested(20, listOf(NlAttrs.u32(21, 9), NlAttrs.u32(25, 77)))))))
        assertEquals(KernelEvent.Signal(9, 77), ReKernelProtocol.parseEvent(NetlinkCodec.decode(signal).single(), FAMILY))

        val network = eventMessage(listOf(NlAttrs.nested(1, listOf(NlAttrs.nested(30, listOf(NlAttrs.u32(31, 0), NlAttrs.u32(32, 10151)))))))
        assertEquals(KernelEvent.NetworkWake(10151), ReKernelProtocol.parseEvent(NetlinkCodec.decode(network).single(), FAMILY))

        val otherFamily = NetlinkCodec.encode(FAMILY + 1, 1, 1, emptyList())
        assertNull(ReKernelProtocol.parseEvent(NetlinkCodec.decode(otherFamily).single(), FAMILY))
    }

    @Test
    fun `buffer-full events are recognised and errors detected`() {
        val full = eventMessage(listOf(NlAttrs.nested(1, listOf(NlAttrs.nested(10, listOf(NlAttrs.u32(11, 3)))))))
        val wake = ReKernelProtocol.parseEvent(NetlinkCodec.decode(full).single(), FAMILY) as KernelEvent.BinderWake
        assertTrue(wake.isBufferFull)

        val header = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(16).putShort(2).putShort(0).putInt(1).putInt(0).array()
        assertTrue(ReKernelProtocol.isError(NetlinkCodec.decode(header)))
        assertFalse(ReKernelProtocol.isError(NetlinkCodec.decode(ReKernelProtocol.familyRequest(1))))
    }

    @Test
    fun `async rule request has the documented length for the documented example`() {
        // The published example: ("android.view.IWindow", any code, SKIP) is a 64-byte message.
        val bytes = ReKernelProtocol.addFreeAsync(FAMILY, "android.view.IWindow", -1, ReKernelProtocol.AsyncMode.SKIP, 7)
        assertEquals(64, bytes.size)
        val message = NetlinkCodec.decode(bytes).single()
        assertEquals(ReKernelProtocol.CMD_ADD_FREE_ASYNC, message.command)
        assertEquals("android.view.IWindow", message.attr(42)?.string())
        assertEquals(0xFFFFFFFFL, message.attr(43)?.u32())
        assertEquals(1, message.attr(41)?.u8())
    }

    private fun eventMessage(sections: List<dev.freezerx.kernel.netlink.NlAttr>): ByteArray =
        NetlinkCodec.encode(FAMILY, ReKernelProtocol.CMD_EVENT, 1, sections)

    private companion object {
        const val FAMILY = 0x1D
    }
}
