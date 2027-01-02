package gateway.down

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import gateway.cache.Cache
import gateway.cache.CommandsWindow
import gateway.cache.EnumTypes
import gateway.cache.InterfaceComponents
import gateway.cache.NativeInterface
import gateway.cache.VarTypes
import gateway.config.GatewayConfig
import gateway.session.InterfaceTree
import gateway.session.VarpMirror
import gateway.tsps.TspsPacket
import gateway.tsps.TspsServerPacket
import gateway.tsps.TspsWriter
import net.rsprot.protocol.game.outgoing.interfaces.IfSetHide
import net.rsprot.protocol.game.outgoing.misc.player.RunClientScript
import net.rsprot.protocol.message.OutgoingGameMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class NativeSearchFocusTest {
    private val cache = Cache.open(GatewayConfig.load().cacheDirectory)
    private val sent = mutableListOf<OutgoingGameMessage>()
    private val group = 30007
    private val base = group shl 16
    private val modal = (161 shl 16) or 16
    private val layout = checkNotNull(NativeInterface.read(group, """
        {"groupId":30007,"widgets":[
          {"fileId":0,"type":0,"parentUid":-1},
          {"fileId":1,"type":0,"parentUid":$base},
          {"fileId":2,"type":4,"parentUid":${base or 1}},
          {"fileId":3,"type":3,"parentUid":${base or 1},"color":0}
        ],"search":{"inputComponent":2,"backgroundComponent":3,"textTemplate":"%s"}}
    """.trimIndent()))
    private val interfaces = Interfaces(VarpMirror(VarTypes(cache)), InterfaceTree(EnumTypes(cache)),
        StockMarket { sent += it }, {}, { true }, { sent += it },
        nativeInterface = { layout.takeIf { _ -> it == group } }, widgetParent = InterfaceComponents(cache)::parentOf)

    private fun open(target: Int = modal, id: Int = group) {
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
            TspsWriter().i32(target).u16(id).u8(0).body()))
        sent.clear()
    }

    private fun hidden(uid: Int, hide: Boolean) {
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_SET_HIDDEN,
            TspsWriter().i32(uid).u8(if (hide) 1 else 0).body()))
    }

    @Test
    fun `hiding a search its ancestors or mount releases typing before hiding the widget`() {
        val focus = checkNotNull(layout.search).focus
        for (uid in listOf(base or 2, base or 3, base or 1, base, modal, (161 shl 16) or 15)) {
            open()
            hidden(uid, true)
            assertEquals(focus to listOf(0), (sent.first() as RunClientScript).let { it.id to it.values }, "uid $uid")
            assertTrue(sent.last() is IfSetHide)
            sent.clear()
            hidden(uid, false)
            assertEquals(1, sent.size, "showing uid $uid must not steal focus")
            assertTrue(sent.single() is IfSetHide)
        }
    }

    @Test
    fun `hiding unrelated content leaves search focus alone`() {
        open()
        hidden(base or 100, true)
        assertTrue(sent.single() is IfSetHide)
    }

    @Test
    fun `hiding Commands releases its native search too`() {
        open(id = CommandsWindow.GROUP)
        hidden(CommandsWindow.uid(CommandsWindow.ROOT), true)
        assertEquals(CommandsWindow.FOCUS to listOf(0),
            (sent.first() as RunClientScript).let { it.id to it.values })
        assertTrue(sent.last() is IfSetHide)
    }

    @Test
    fun `hiding a native parent window releases searches in its nested window`() {
        val parentGroup = 30009
        val parentBase = parentGroup shl 16
        val parent = checkNotNull(NativeInterface.read(parentGroup, """
            {"groupId":30009,"widgets":[
              {"fileId":0,"type":0,"parentUid":-1},
              {"fileId":2,"type":0,"parentUid":$parentBase}
            ]}
        """.trimIndent()))
        val gateway = Interfaces(VarpMirror(VarTypes(cache)), InterfaceTree(EnumTypes(cache)),
            StockMarket { sent += it }, {}, { true }, { sent += it },
            nativeInterface = { if (it == parentGroup) parent else layout.takeIf { _ -> it == group } })
        for ((target, id) in listOf(modal to parentGroup, (parentBase or 2) to group)) {
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
                TspsWriter().i32(target).u16(id).u8(0).body()))
        }
        sent.clear()
        gateway.handle(TspsPacket(TspsServerPacket.WIDGET_SET_HIDDEN,
            TspsWriter().i32(parentBase).u8(1).body()))
        assertEquals(checkNotNull(layout.search).focus to listOf(0),
            (sent.first() as RunClientScript).let { it.id to it.values })
        assertTrue(sent.last() is IfSetHide)
    }

    @Test
    fun `generated search scripts release hidden ancestors and refuse to focus hidden fields`() {
        val directory = Files.createTempDirectory("native-search-focus-")
        val output = directory.resolve("replay.log")
        try {
            for (script in layout.scripts()) Files.write(directory.resolve("${script.group}.bin"), script.data)
            val search = checkNotNull(layout.search)
            val manifest = JsonObject().apply {
                addProperty("group", group)
                addProperty("input", search.input)
                addProperty("background", search.background)
                addProperty("query", search.query)
                addProperty("focusState", search.focusState)
                add("widgets", JsonArray().apply {
                    layout.widgets.forEach { (component, definition) ->
                        add(definition.deepCopy().apply { addProperty("uid", base or component) })
                    }
                    for (component in listOf(search.query, search.focusState)) add(JsonObject().apply {
                        addProperty("uid", base or component)
                        addProperty("fileId", component)
                        addProperty("type", 4)
                        addProperty("parentUid", base)
                        addProperty("isHidden", true)
                        addProperty("text", "")
                    })
                })
            }
            Files.writeString(directory.resolve("manifest.json"), manifest.toString())
            val process = ProcessBuilder("node", "node_modules/tsx/dist/cli.mjs", "tests/widget-cache-panels.test.ts",
                "--native-search-scripts-directory", directory.toString()).directory(Path.of("client").toAbsolutePath().toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start()
            val finished = process.waitFor(60, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            assertTrue(finished, "native search replay timed out: ${Files.readString(output)}")
            assertEquals(0, process.exitValue(), Files.readString(output))
        } finally {
            Files.list(directory).use { paths -> paths.forEach { Files.deleteIfExists(it) } }
            Files.deleteIfExists(directory)
        }
    }
}
