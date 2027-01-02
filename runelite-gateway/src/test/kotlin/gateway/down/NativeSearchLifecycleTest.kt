package gateway.down

import gateway.cache.Container
import gateway.cache.EnumTypes
import gateway.cache.InterfaceComponents
import gateway.cache.NativeKeyboardFocus
import gateway.cache.ServedCache
import gateway.cache.VarTypes
import gateway.headless.TestCache
import gateway.session.InterfaceTree
import gateway.session.VarpMirror
import gateway.tsps.TspsPacket
import gateway.tsps.TspsServerPacket
import gateway.tsps.TspsWriter
import net.rsprot.protocol.game.outgoing.misc.player.RunClientScript
import net.rsprot.protocol.message.OutgoingGameMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class NativeSearchLifecycleTest {
    private val cache = TestCache.cache

    @Test
    fun `closing or replacing a keyboard owner releases its lock on every layout`() {
        val owners = mapOf(595 to 30051, 980 to 30051, 558 to 30051, 134 to 2158,
            621 to 2158, 312 to 6123, 698 to 6123, 446 to 6125, 6 to 6125)
        for (root in listOf(161, 548, 164)) for ((owner, cleanup) in owners) {
            val sent = mutableListOf<OutgoingGameMessage>()
            val tree = InterfaceTree(EnumTypes(cache))
            val gateway = Interfaces(VarpMirror(VarTypes(cache)), tree, StockMarket { sent += it },
                {}, { true }, { sent += it })
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_SET_ROOT, TspsWriter().u16(root).body()))
            val target = (161 shl 16) or if (owner in setOf(595, 980)) 18 else 16
            fun open(group: Int) = gateway.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
                TspsWriter().i32(target).u16(group).u8(1).body()))
            open(owner)
            sent.clear()
            open(owner)
            assertTrue(sent.filterIsInstance<RunClientScript>().none { it.id == cleanup }, "same owner $owner")
            sent.clear()
            open(657)
            assertEquals(listOf(cleanup), sent.filterIsInstance<RunClientScript>().map { it.id }, "replace $owner on $root")
            open(owner)
            sent.clear()
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE, TspsWriter().u16(owner).body()))
            assertEquals(listOf(cleanup), sent.filterIsInstance<RunClientScript>().map { it.id }, "close $owner on $root")
            open(owner)
            sent.clear()
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE_SUB, TspsWriter().i32(target).body()))
            assertEquals(listOf(cleanup), sent.filterIsInstance<RunClientScript>().map { it.id }, "close target $owner on $root")
        }
    }

    @Test
    fun `closing an unrelated interface leaves a mounted search alone`() {
        val sent = mutableListOf<OutgoingGameMessage>()
        val gateway = Interfaces(VarpMirror(VarTypes(cache)), InterfaceTree(EnumTypes(cache)),
            StockMarket { sent += it }, {}, { true }, { sent += it })
        for ((slot, group) in listOf(18 to 595, 16 to 12)) gateway.handle(TspsPacket(
            TspsServerPacket.WIDGET_OPEN_SUB, TspsWriter().i32((161 shl 16) or slot).u16(group).u8(1).body()))
        sent.clear()
        gateway.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE_SUB, TspsWriter().i32((161 shl 16) or 16).body()))
        assertTrue(sent.none { it is RunClientScript })
    }

    @Test
    fun `hiding a stock search window or its gameframe ancestor releases its keyboard lock`() {
        for ((owner, component) in NativeKeyboardFocus.roots) for (hideHost in listOf(false, true)) {
            val sent = mutableListOf<OutgoingGameMessage>()
            val gateway = Interfaces(VarpMirror(VarTypes(cache)), InterfaceTree(EnumTypes(cache)),
                StockMarket { sent += it }, {}, { true }, { sent += it }, widgetParent = InterfaceComponents(cache)::parentOf)
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
                TspsWriter().i32((161 shl 16) or 16).u16(owner).u8(1).body()))
            sent.clear()
            val hidden = if (hideHost) (161 shl 16) or 15 else (owner shl 16) or component
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_SET_HIDDEN, TspsWriter().i32(hidden).u8(1).body()))
            assertEquals(1, sent.filterIsInstance<RunClientScript>().size, "hide owner $owner host $hideHost")
            sent.clear()
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_SET_HIDDEN, TspsWriter().i32(hidden).u8(0).body()))
            assertTrue(sent.none { it is RunClientScript }, "showing a native window must not reclaim typing")
        }
    }

    @Test
    fun `closing a parent releases its nested stock keyboard owner`() {
        for (closeByGroup in listOf(false, true)) {
            val sent = mutableListOf<OutgoingGameMessage>()
            val gateway = Interfaces(VarpMirror(VarTypes(cache)), InterfaceTree(EnumTypes(cache)),
                StockMarket { sent += it }, {}, { true }, { sent += it })
            val parent = 30025
            for ((target, group) in listOf(((161 shl 16) or 18) to parent, ((parent shl 16) or 4) to 595)) {
                gateway.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB, TspsWriter().i32(target).u16(group).u8(1).body()))
            }
            sent.clear()
            if (closeByGroup) gateway.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE, TspsWriter().u16(parent).body()))
            else gateway.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE_SUB, TspsWriter().i32((161 shl 16) or 18).body()))
            assertEquals(listOf(listOf(595)), sent.filterIsInstance<RunClientScript>()
                .filter { it.id == NativeKeyboardFocus.RESET_SCRIPT }.map { it.values })
        }
    }

    @Test
    fun `the served cleanup restores real stock production keyboard listeners`() {
        val served = ServedCache(cache, source = { "" }).current
        val bytes = Container.decompress(requireNotNull(served.container(12, NativeKeyboardFocus.RESET_SCRIPT)))
        val binary = Files.createTempFile("native-keyboard-focus-", ".bin")
        val output = Files.createTempFile("native-keyboard-focus-", ".log")
        try {
            Files.write(binary, bytes)
            val client = Path.of("client").toAbsolutePath()
            val process = ProcessBuilder("node", "node_modules/tsx/dist/cli.mjs", "tests/widget-cache-panels.test.ts",
                "--native-focus-cleanup-script", binary.toString()).directory(client.toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start()
            val finished = process.waitFor(60, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            assertTrue(finished, "native focus cache replay timed out: ${Files.readString(output)}")
            assertEquals(0, process.exitValue(), Files.readString(output))
            assertTrue(Files.readString(output).contains("Native search-owner cleanup restores Cut/Cook/Smelt Space"),
                "native cache assertions did not run: ${Files.readString(output)}")
        } finally {
            Files.deleteIfExists(binary)
            Files.deleteIfExists(output)
        }
    }
}
