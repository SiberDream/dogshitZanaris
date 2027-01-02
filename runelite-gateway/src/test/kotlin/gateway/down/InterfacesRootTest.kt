package gateway.down

import gateway.cache.Cache
import gateway.cache.BestiaryMapPins
import gateway.cache.BestiaryMinimapPins
import gateway.cache.CommandsWindow
import gateway.cache.EnumTypes
import gateway.cache.GroupFiles
import gateway.cache.InterfaceComponents
import gateway.cache.NativeInterface
import gateway.cache.NativeKeyboardFocus
import gateway.cache.NpcIconZoom
import gateway.cache.NpcTypes
import gateway.cache.CHAT_KEY_LISTENER
import gateway.cache.VarTypes
import gateway.config.GatewayConfig
import gateway.session.InterfaceTree
import gateway.session.VarpMirror
import gateway.tsps.TspsPacket
import gateway.tsps.TspsServerPacket
import gateway.tsps.TspsWriter
import net.rsprot.protocol.game.outgoing.interfaces.IfCloseSub
import net.rsprot.protocol.game.outgoing.interfaces.IfMoveSub
import net.rsprot.protocol.game.outgoing.interfaces.IfOpenSub
import net.rsprot.protocol.game.outgoing.interfaces.IfOpenTop
import net.rsprot.protocol.game.outgoing.interfaces.IfSetEventsV2
import net.rsprot.protocol.game.outgoing.misc.player.RunClientScript
import net.rsprot.protocol.game.outgoing.interfaces.IfSetText
import net.rsprot.protocol.message.OutgoingGameMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A root change (a game client layout chosen in the settings) moves tsps's mounts, as live does. */
class InterfacesRootTest {
    private val cache = Cache.open(GatewayConfig.load().cacheDirectory)
    private val enums = EnumTypes(cache)
    private val sent = ArrayList<OutgoingGameMessage>()
    private val interfaces =
        Interfaces(VarpMirror(VarTypes(cache)), InterfaceTree(enums), StockMarket { sent += it }, {}, { true }, { sent += it })

    @Test
    fun `widget action updates preserve indexes and clear labels omitted by the server`() {
        val widget = (30022 shl 16) or 2000
        val body = TspsWriter().i32(widget).u8(3).string("Set quantity").string("").string("Remove quantity").body()
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_SET_ACTIONS, body))
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_SET_ACTIONS, TspsWriter().i32(widget).u8(0).body()))
        val updates = sent.filterIsInstance<RunClientScript>()
        assertEquals(listOf(NativeInterface.ACTIONS_SCRIPT, NativeInterface.ACTIONS_SCRIPT), updates.map { it.id })
        assertEquals(listOf(widget, "Set quantity", "", "Remove quantity") + List(7) { "" }, updates[0].values)
        assertEquals(listOf(widget) + List(10) { "" }, updates[1].values)
    }

    @Test
    fun `Monster Examine fits its body into the preview widget`() {
        val group = 30021
        val uid = (group shl 16) or 4
        val graardor = 2215
        val fitter = NpcIconZoom(cache, NpcTypes(cache))
        val layout = checkNotNull(NativeInterface.read(group, """
            {"groupId":30021,"widgets":[
                {"fileId":0,"type":0,"parentUid":-1},
                {"fileId":4,"type":6,"rawWidth":214,"rawHeight":150,"npcFullBody":true,"npcPreviewFit":true,
                 "rotationX":160,"rotationY":256,"modelZoom":600}
            ]}
        """.trimIndent()))
        val gateway = Interfaces(VarpMirror(VarTypes(cache)), InterfaceTree(enums), StockMarket { sent += it },
            {}, { true }, { sent += it }, nativeInterface = { layout.takeIf { _ -> it == group } }, npcIconZoom = fitter)
        gateway.handle(TspsPacket(TspsServerPacket.WIDGET_SET_NPC_HEAD, TspsWriter().i32(uid).u16(graardor).body()))
        val camera = fitter.preview(graardor, 214, 150, 160, 256, 600)
        val preview = sent.single() as RunClientScript
        assertTrue(camera.orthographic)
        assertEquals(NativeInterface.NPC_PREVIEW_SCRIPT, preview.id)
        assertEquals(listOf(graardor, uid, camera.offsetX, camera.offsetY, 160, 256, 0, camera.zoom, 1), preview.values)
    }

    @Test
    fun `missing legacy widgets cannot knock out a working modal`() {
        val components = InterfaceComponents(cache)
        val safe = Interfaces(VarpMirror(VarTypes(cache)), InterfaceTree(enums), StockMarket { sent += it },
            {}, components::exists, { sent += it }, hasGroup = components::hasGroup)
        safe.handle(TspsPacket(TspsServerPacket.WIDGET_SET_ROOT, TspsWriter().u16(RESIZABLE).body()))
        safe.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN, TspsWriter().u16(BANK).u8(1).body()))
        sent.clear()
        safe.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN, TspsWriter().u16(11169).u8(1).body()))
        safe.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB, TspsWriter().i32(RESIZABLE shl 16 or 65000).u16(BANK).u8(0).body()))
        assertTrue(sent.isEmpty())
        safe.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE, TspsWriter().u16(BANK).body()))
        assertEquals(MAIN_MODAL, (sent.single() as IfCloseSub).combinedId)
    }

    @Test
    fun `switching layout moves the gameframe onto the new root and back`() {
        root(RESIZABLE)
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB, TspsWriter().i32(CHATBOX_SLOT).u16(CHATBOX).u8(1).body()))
        sent.clear()

        root(FIXED)
        val onFixed = InterfaceTree(enums).apply { setRoot(FIXED) }.remap(CHATBOX_SLOT)
        // The client's window goes fixed first (script 3998, layout 0), then the root opens.
        val windowMode = sent[0] as RunClientScript
        assertEquals(3998 to listOf<Any>(0), windowMode.id to windowMode.values)
        assertEquals(FIXED, (sent[1] as IfOpenTop).interfaceId)
        val move = sent.filterIsInstance<IfMoveSub>().single()
        assertEquals(CHATBOX_SLOT to onFixed, move.sourceCombinedId to move.destinationCombinedId)
        sent.clear()

        root(MODERN)
        assertEquals(listOf<Any>(2), sent.filterIsInstance<RunClientScript>().single().values, "resizable modern is layout 2")
        sent.clear()
        root(RESIZABLE)
        assertEquals(listOf<Any>(1), sent.filterIsInstance<RunClientScript>().single().values, "resizable classic is layout 1")
        val back = sent.filterIsInstance<IfMoveSub>().single()
        assertEquals(InterfaceTree(enums).apply { setRoot(MODERN) }.remap(CHATBOX_SLOT) to CHATBOX_SLOT, back.sourceCombinedId to back.destinationCombinedId)
    }

    @Test
    fun `the same root again moves nothing`() {
        root(RESIZABLE)
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB, TspsWriter().i32(CHATBOX_SLOT).u16(CHATBOX).u8(1).body()))
        sent.clear()
        root(RESIZABLE)
        assertEquals(listOf(RunClientScript::class, IfOpenTop::class), sent.map { it::class })
    }

    @Test
    fun `closing or replacing commands restores the chat keyboard`() {
        val group = CommandsWindow.GROUP
        val commandWindow = TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
            TspsWriter().i32(MAIN_MODAL).u16(group).u8(0).body())
        root(RESIZABLE)
        interfaces.handle(commandWindow)
        sent.clear()
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE, TspsWriter().u16(group).body()))
        assertEquals(CHAT_KEY_LISTENER, (sent.first() as RunClientScript).id)
        assertEquals(listOf(1), (sent.first() as RunClientScript).values)
        assertTrue(sent.last() is IfCloseSub)

        interfaces.handle(commandWindow)
        sent.clear()
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
            TspsWriter().i32(MAIN_MODAL).u16(BANK).u8(0).body()))
        assertEquals(CHAT_KEY_LISTENER, (sent.first() as RunClientScript).id)
        assertEquals(listOf(1), (sent.first() as RunClientScript).values)
        assertEquals(BANK, (sent.last() as IfOpenSub).interfaceId)
    }

    @Test
    fun `a custom shop opens its stock shop in a native child mount and enables its own buttons`() {
        val group = 30009
        val shopContainer = (group shl 16) or 2
        val layout = checkNotNull(NativeInterface.read(group, """
            {"groupId":30009,"widgets":[
                {"fileId":0,"type":0,"parentUid":-1},
                {"fileId":2,"type":0,"parentUid":1966669824},
                {"fileId":6,"type":4,"parentUid":1966669824,"flags":2,"actions":["Toggle"]}
            ]}
        """.trimIndent()))
        assertEquals((0..6).toList(), layout.group.files.toList(), "the native open listener cannot skip missing file IDs")
        val padding = GroupFiles.split(layout.group.data, layout.group.files).getValue(1)
        assertEquals(0.toByte(), padding[1], "padding is an inert layer")
        assertEquals(1.toByte(), padding[18], "padding stays hidden")
        assertFalse(InterfaceComponents(cache, nativeInterface = { layout.takeIf { native -> native.group.group == it } })
            .exists(group, 1), "only authored component IDs receive game packets")
        val mounted = Interfaces(VarpMirror(VarTypes(cache)), InterfaceTree(enums), StockMarket { sent += it }, {},
            { it ushr 16 != group || (it and 0xffff) in layout.group.files }, { sent += it },
            nativeInterface = { layout.takeIf { requested -> requested.group.group == it } })
        mounted.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
            TspsWriter().i32((161 shl 16) or 34).u16(group).u8(0).body()))
        mounted.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
            TspsWriter().i32(shopContainer).u16(300).u8(0).body()))
        val opened = sent.filterIsInstance<IfOpenSub>()
        assertEquals(listOf(group, 300), opened.map { it.interfaceId })
        assertEquals(shopContainer, opened.last().destinationCombinedId)
        assertTrue(sent.any { it is IfSetEventsV2 })
    }

    @Test
    fun `native paged search forwards authenticated queries and requests pages as the viewport scrolls`() {
        val group = 30022
        val layout = checkNotNull(NativeInterface.read(group, """
            {"groupId":30022,"widgets":[
                {"fileId":0,"type":0,"parentUid":-1},
                {"fileId":1,"type":3},{"fileId":2,"type":4},{"fileId":3,"type":0,"width":240,"height":96},
                {"fileId":4,"type":0},{"fileId":6,"type":4},{"fileId":7,"type":4},{"fileId":8,"type":4},
                {"fileId":11,"type":4,"fontId":494,"rawHeight":24,"actions":["Select"]},
                {"fileId":12,"type":3,"rawHeight":24},{"fileId":13,"type":5},{"fileId":14,"type":4}
            ],"search":{"inputComponent":2,"backgroundComponent":1,"socket":{
                "requestComponent":7,"responseComponent":8,"sessionComponent":6,"pageSize":40
            }},"list":{"viewComponent":3,"scrollbarComponent":4,"slotCount":1,"rowHeight":24,
                "labelStart":11,"backgroundStart":12,"iconStart":13,
                "leafActions":["Spawn 1","Spawn 5","Spawn 10","Spawn X"]},
            "status":{"component":14,"matches":"%total results"}}
        """.trimIndent()))
        val requests = mutableListOf<ByteArray>()
        val windows = NativeWindows({ sent += it }, { requests += it }, { null })
        windows.open(layout, MAIN_MODAL)
        windows.text(group, 6, "private-session")
        assertTrue(windows.input("tsps-native-window:30022:q:rune:"))
        assertEquals(251, requests.single().first().toUByte().toInt())
        assertTrue(requests.single().decodeToString().contains(
            """{"session":"private-session","sequence":1,"query":"rune","offset":0}""",
        ))

        windows.text(group, 8, """{"session":"private-session","sequence":1,"query":"rune","offset":0,"total":120,
            "rows":[{"id":33000,"name":"Rune sword","icon":1289}]}""")
        windows.flush()
        val row = sent.filterIsInstance<RunClientScript>().single { it.values.contains("Rune sword") }
        val arguments = row.values.filterIsInstance<String>()
        assertEquals(listOf("Spawn 1", "Spawn 5", "Spawn 10", "Spawn X"), arguments.takeLast(4))
        assertTrue(windows.input(arguments[2] + "4"))
        assertTrue(requests.last().contentEquals(gateway.tsps.TspsClientPacket.ifButtonX(group shl 16 or 11, 33000, 1289, 4)))
        assertTrue(sent.filterIsInstance<IfSetText>().any { it.text == "120 results" })

        assertTrue(windows.input("tsps-native-window:30022:v:240:96:45"))
        assertTrue(requests.any { it.decodeToString().contains("\"offset\":40") })
        windows.close(MAIN_MODAL)
        val count = requests.size
        assertTrue(windows.input("tsps-native-window:30022:q:ignored:"))
        assertEquals(count, requests.size)
    }

    @Test
    fun `League X relic window searches destinations and sends the matching row id`() {
        val group = 30027
        val script = """
            const { attach } = require('./server/plugins/modes/leaguerelics/TeleportWindow.LeagueRelics');
            attach({
                registerCustomInterface: layout => console.log(JSON.stringify(layout)),
                onInterfaceActionButton() {}, onCustomEvent() {}, onPlayerLogout() {}
            });
        """.trimIndent()
        val process = ProcessBuilder("node", "-e", script).redirectErrorStream(true).start()
        val body = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(0, process.waitFor(), body)
        val layout = checkNotNull(NativeInterface.read(group, body))
        val list = checkNotNull(layout.list)
        val requests = mutableListOf<ByteArray>()
        val windows = NativeWindows({ sent += it }, { requests += it }, { null })
        windows.open(layout, MAIN_MODAL)
        windows.text(group, checkNotNull(layout.search).data.single(), """[
            {"id":1,"header":true,"name":"Fairy rings"},
            {"id":2,"name":"AIQ - Mudskipper Point"},
            {"id":3,"name":"BIP - Mort Myre"}
        ]""")
        assertTrue(windows.input("tsps-native-window:30027:q:mudskipper:"))
        windows.flush()
        val rows = sent.filterIsInstance<RunClientScript>()
        assertTrue(rows.none { it.values.contains("BIP - Mort Myre") })
        val row = rows.single { it.values.contains("AIQ - Mudskipper Point") }
        val action = row.values.filterIsInstance<String>().first { it.startsWith("tsps-native-window:") }
        assertTrue(windows.input(action + "1"))
        assertTrue(requests.single().contentEquals(gateway.tsps.TspsClientPacket.ifButtonX(group shl 16 or list.label, 2, -1, 1)))
    }

    @Test
    fun `Bestiary keeps every valid map pin and highlights the point selected in the navigator`() {
        val group = NativeInterface.BESTIARY_MAP
        val layout = checkNotNull(NativeInterface.read(group, """{"groupId":$group,"widgets":[{"fileId":0,"type":0,"parentUid":-1}]}"""))
        val windows = NativeWindows({ sent += it }, {}, { null })
        val expires = System.currentTimeMillis() + 600_000
        val first = (3222 shl 14) or 3218
        val second = (1 shl 28) or (3200 shl 14) or 3200
        assertTrue(windows.bestiaryMap("""{"channel":"bestiary","data":{"type":"find","focusIndex":0,"expiresAt":$expires,
            "points":[{"x":3222,"y":3218,"plane":0},{"x":3200,"y":3200,"plane":1},{"x":20000,"y":3218,"plane":0}]}}"""))
        windows.open(layout, 595 shl 16)
        windows.flush()
        val scripts = sent.filterIsInstance<RunClientScript>()
        assertEquals(listOf(first), scripts.single { it.id == NativeInterface.MAP_FOCUS_SCRIPT }.values)
        assertEquals(listOf(listOf(0, second, 0), listOf(1, first, 1)),
            scripts.filter { it.id == BestiaryMapPins.CREATE }.map { it.values })
        assertEquals(listOf(2), scripts.last().values)
        sent.clear()
        windows.closeGroup(group)
        assertTrue(sent.filterIsInstance<RunClientScript>().any { it.id == BestiaryMapPins.TRACK && it.values == listOf(0) })
    }

    @Test
    fun `Bestiary minimap persists outside the map and follows area visibility and gameframe switches`() {
        val windows = NativeWindows({ sent += it }, {}, { null })
        val resizable = checkNotNull(BestiaryMinimapPins.layer(cache, RESIZABLE))
        val fixed = checkNotNull(BestiaryMinimapPins.layer(cache, FIXED))
        val expires = System.currentTimeMillis() + 30_000
        val points = """[{"x":3222,"y":3218,"plane":0},{"x":3200,"y":3200,"plane":1}]"""
        fun setEligibility(enabled: Boolean) {
            sent.clear()
            assertTrue(windows.bestiaryMap("""{"channel":"bestiary","data":{"type":"minimap","enabled":$enabled}}"""))
            windows.flush()
        }
        fun tracking(layer: BestiaryMinimapPins.Layer, count: Int) =
            sent.filterIsInstance<RunClientScript>().any {
                it.id == BestiaryMinimapPins.TRACK && it.values == listOf(layer.uid, layer.minimap, count)
            }

        windows.minimapRoot(resizable)
        windows.flush()
        assertTrue(sent.isEmpty(), "an unused minimap does not run Bestiary scripts")
        windows.bestiaryMap("""{"channel":"bestiary","data":{"type":"find","focusIndex":1,"expiresAt":$expires,"points":$points,"minimap":true}}""")
        windows.flush()
        val markers = sent.filterIsInstance<RunClientScript>().filter { it.id == BestiaryMinimapPins.CREATE }
        assertEquals(8, markers.count { it.values[2] == -1 })
        assertEquals(listOf(listOf(resizable.uid, 8, (3222 shl 14) or 3218, 0),
            listOf(resizable.uid, 9, (1 shl 28) or (3200 shl 14) or 3200, 1)), markers.takeLast(2).map { it.values })
        assertTrue(tracking(resizable, 2))

        setEligibility(false)
        assertEquals(2, sent.size, "stop updating and remove the old markers in a private area")
        setEligibility(true)
        assertTrue(tracking(resizable, 2))
        sent.clear()
        windows.minimapRoot(fixed)
        windows.flush()
        assertTrue(tracking(fixed, 2))
        sent.clear()
        windows.bestiaryMap("""{"channel":"bestiary","data":{"type":"clear"}}""")
        windows.flush()
        assertEquals(2, sent.size)
        assertTrue(sent.none { it is RunClientScript && it.id == BestiaryMinimapPins.CREATE })
        sent.clear()
        windows.minimapRoot(resizable)
        windows.flush()
        assertTrue(tracking(resizable, 0), "returning to an old gameframe clears its previous markers")
    }

    @Test
    fun `a modal from WIDGET_OPEN moves with the layout and still closes`() {
        root(RESIZABLE)
        open(BANK)
        val opened = sent.filterIsInstance<IfOpenSub>().single()
        assertEquals(MAIN_MODAL, opened.destinationCombinedId)
        sent.clear()

        // The client keeps the modal open on the old root's component when the root changes.
        root(FIXED)
        val onFixed = InterfaceTree(enums).apply { setRoot(FIXED) }.remap(MAIN_MODAL)
        val move = sent.filterIsInstance<IfMoveSub>().single()
        assertEquals(MAIN_MODAL to onFixed, move.sourceCombinedId to move.destinationCombinedId)
        sent.clear()

        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE, TspsWriter().u16(BANK).body()))
        assertEquals(onFixed, (sent.single() as IfCloseSub).combinedId)
        // Closed, it stays behind on the next layout change.
        sent.clear()
        root(RESIZABLE)
        assertTrue(sent.none { it is IfMoveSub })
    }

    @Test
    fun `a targeted search closes on its moved destination after successive layout changes`() {
        root(RESIZABLE)
        val group = CommandsWindow.GROUP
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
            TspsWriter().i32(MAIN_MODAL).u16(group).u8(0).body()))
        root(FIXED)
        root(MODERN)
        val target = InterfaceTree(enums).apply { setRoot(MODERN) }.remap(MAIN_MODAL)
        sent.clear()

        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE, TspsWriter().u16(group).body()))
        assertEquals(listOf(1), sent.filterIsInstance<RunClientScript>().single { it.id == CHAT_KEY_LISTENER }.values)
        assertEquals(target, sent.filterIsInstance<IfCloseSub>().single().combinedId,
            "restoring chat also removes the mounted search listener")
        sent.clear()
        root(RESIZABLE)
        assertTrue(sent.none { it is IfMoveSub }, "a closed search cannot move back onto the next root")
    }

    @Test
    fun `targeted close releases an untargeted stock search before detaching its owner`() {
        root(RESIZABLE)
        open(595)
        sent.clear()
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE_SUB, TspsWriter().i32(MAIN_MODAL).body()))
        val reset = sent.filterIsInstance<RunClientScript>().single()
        assertEquals(NativeKeyboardFocus.RESET_SCRIPT to listOf(595), reset.id to reset.values)
        assertEquals(MAIN_MODAL, sent.filterIsInstance<IfCloseSub>().single().combinedId)
    }

    @Test
    fun `closing or replacing a moved parent releases its nested stock search and forgets it`() {
        val parent = 30009
        val child = (parent shl 16) or 2
        for (exit in listOf("group", "target", "targeted replacement", "untargeted replacement")) {
            val tree = InterfaceTree(enums)
            val gateway = Interfaces(VarpMirror(VarTypes(cache)), tree, StockMarket { sent += it },
                {}, { true }, { sent += it })
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
                TspsWriter().i32(MAIN_MODAL).u16(parent).u8(0).body()))
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
                TspsWriter().i32(child).u16(595).u8(1).body()))
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_SET_ROOT, TspsWriter().u16(FIXED).body()))
            sent.clear()
            val packet = when (exit) {
                "group" -> TspsPacket(TspsServerPacket.WIDGET_CLOSE, TspsWriter().u16(parent).body())
                "target" -> TspsPacket(TspsServerPacket.WIDGET_CLOSE_SUB, TspsWriter().i32(MAIN_MODAL).body())
                "targeted replacement" -> TspsPacket(TspsServerPacket.WIDGET_OPEN_SUB,
                    TspsWriter().i32(MAIN_MODAL).u16(BANK).u8(0).body())
                else -> TspsPacket(TspsServerPacket.WIDGET_OPEN, TspsWriter().u16(BANK).u8(1).body())
            }
            gateway.handle(packet)
            assertEquals(listOf(listOf(595)), sent.filterIsInstance<RunClientScript>()
                .filter { it.id == NativeKeyboardFocus.RESET_SCRIPT }.map { it.values }, exit)
            assertEquals(null, tree.targetAt(595), "$exit forgets the closed child")
            assertEquals(null, tree.groupAt(child))
            sent.clear()
            gateway.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE, TspsWriter().u16(595).body()))
            assertTrue(sent.isEmpty(), "$exit cannot close a stale child again")
        }
    }

    @Test
    fun `a modal replaced by another moves once`() {
        root(RESIZABLE)
        open(BANK)
        open(SHOP)
        sent.clear()
        root(FIXED)
        assertEquals(1, sent.filterIsInstance<IfMoveSub>().size)
        // The bank went when the shop took its place; only the shop closes.
        sent.clear()
        interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_CLOSE, TspsWriter().u16(BANK).body()))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `the welcome screen is up from its root until the gameframe's`() {
        assertFalse(interfaces.welcomeShown)
        root(WELCOME_SCREEN)
        assertTrue(interfaces.welcomeShown)
        root(RESIZABLE)
        assertFalse(interfaces.welcomeShown)
    }

    private fun open(group: Int) = interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_OPEN, TspsWriter().u16(group).u8(1).body()))

    private fun root(group: Int) = interfaces.handle(TspsPacket(TspsServerPacket.WIDGET_SET_ROOT, TspsWriter().u16(group).body()))

    private companion object {
        const val RESIZABLE = 161
        const val FIXED = 548
        const val MODERN = 164
        const val CHATBOX = 162
        const val BANK = 12
        const val SHOP = 300
        const val WELCOME_SCREEN = 378

        /** Where tsps's WIDGET_OPEN puts a modal on the resizable root. */
        const val MAIN_MODAL = (161 shl 16) or 16
        /** Where tsps mounts the chatbox on the resizable root. */
        const val CHATBOX_SLOT = (161 shl 16) or 96
    }
}
