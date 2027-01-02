package gateway.cache

import gateway.headless.TestCache
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Base64

/** The served cache follows what tsps's /api/league-content and /api/definition-archives say, read again at each refresh. */
class ServedCacheTest {
    private val cache = TestCache.cache
    private val plain = ClientCache(cache)

    @Test
    fun `League X native relic imports install the catalog instead of falling back to the base cache`() {
        val body = """{"league":9,"datasets":[
            {"key":"structOverrides","rows":[
                {"structId":1124,"params":{"879":"Abundance","884":1}},
                {"structId":204111,"params":{"879":"Abundance","884":1}}
            ]},
            {"key":"enumOverrides","rows":[
                {"enumId":204033,"valueType":"J","defaultValue":-1,"entries":[[3,1124]]}
            ]}
        ]}"""
        val served = ServedCache(cache) { body }.refresh()
        assertEquals(mapOf(3 to 1124), EnumDefinition.decode(checkNotNull(configFile(served, ENUM_GROUP, 204033))).entries)
        assertEquals("Abundance", StructTypes.decode(checkNotNull(configFile(served, StructTypes.STRUCT_GROUP, 1124)))[879])
        assertEquals("Abundance", StructTypes.decode(checkNotNull(configFile(served, StructTypes.STRUCT_GROUP, 209611)))[1279])
    }

    @Test
    fun `only League X serves a native completion script with three appended task words`() {
        val archive = 12
        val group = 9470
        var league = 9
        val served = ServedCache(cache) { """{"league":$league,"datasets":[]}""" }
        val stock = checkNotNull(cache.file(archive, group))
        val patched = Container.decompress(checkNotNull(served.refresh().container(archive, group)))
        val extra = patched.size - stock.size
        assertEquals(153, extra)
        val before = ByteBuffer.wrap(stock)
        val after = ByteBuffer.wrap(patched)
        val switchLength = before.getShort(stock.size - 2).toInt() and 0xffff
        val footer = stock.size - 2 - switchLength - 16
        assertEquals(before.getInt(footer) + 30, after.getInt(footer + extra))
        assertArrayEquals(stock.copyOfRange(1, footer), patched.copyOfRange(1 + extra, footer + extra))
        assertArrayEquals(stock.copyOfRange(footer + 4, stock.size), patched.copyOfRange(footer + extra + 4, patched.size))
        assertEquals(1984, after.getInt(9))
        assertEquals(27, after.getInt(15), "stock tasks skip all three added blocks")
        val types = VarTypes(cache)
        assertTrue(types.varpCount <= 6398, "extension words are beyond rev 243's stock varps")
        listOf(6398, 6400, 6401).forEachIndexed { word, varp ->
            val offset = 45 * word
            assertEquals(2016 + 32 * word, after.getInt(27 + offset))
            assertEquals(6, after.getInt(33 + offset), "skip the current block at its upper bound")
            assertEquals(varp, after.getInt(39 + offset))
            assertEquals(1984 + 32 * word, after.getInt(51 + offset))
            assertTrue(types.hasVarp(varp), "the gateway forwards word $varp")
        }
        league = 6
        assertArrayEquals(stock, Container.decompress(checkNotNull(served.refresh().container(archive, group))))
    }

    @Test
    fun `command shortcuts add one listener without replacing any stock gameframe widget`() {
        var teleports: String? = """{"groupId":30007,"widgets":[{"fileId":0,"type":0,"parentUid":-1}]}"""
        val served = ServedCache(cache, nativeLayouts = mapOf(30007 to { teleports })) { "" }
        val enabled = served.refresh()
        val index = ReferenceTable.decode(Container.decompress(checkNotNull(enabled.container(255, 3))))
        for (root in listOf(161, 164, 548)) {
            val original = cache.files(3, root)
            val ids = index.groups.getValue(root).files
            val actual = GroupFiles.split(Container.decompress(checkNotNull(enabled.container(3, root))), ids)
            assertEquals(original.keys + (original.keys.max() + 1), actual.keys)
            for ((component, bytes) in original) assertArrayEquals(bytes, actual.getValue(component))
        }
        val scripts = CommandShortcuts.scripts()
        assertTrue(scripts.all { enabled.container(it.archive, it.group) != null })
        val keyScript = scripts.single { it.name == "tsps_command_shortcut_key" }
        val homeKey = ByteBuffer.allocate(31)
            .putShort(Op.ILOAD.id.toShort()).putInt(0)
            .putShort(Op.ICONST.id.toShort()).putInt(53) // H
            .putShort(Op.IF_ICMPNE.id.toShort()).putInt(3)
            .putShort(Op.SCONST.id.toShort()).put("home".toByteArray()).put(0)
            .putShort(Op.DOCHEAT.id.toShort()).put(0)
            .putShort(Op.RETURN.id.toShort()).put(0)
            .array()
        assertTrue(keyScript.data.asList().windowed(homeKey.size).contains(homeKey.asList()))
        val teleportsKeys = ByteBuffer.allocate(36)
            .putShort(Op.ILOAD.id.toShort()).putInt(0)
            .putShort(Op.ICONST.id.toShort()).putInt(36) // T
            .putShort(Op.IF_ICMPEQ.id.toShort()).putInt(3)
            .putShort(Op.ILOAD.id.toShort()).putInt(0)
            .putShort(Op.ICONST.id.toShort()).putInt(57) // semicolon
            .putShort(Op.IF_ICMPNE.id.toShort()).putInt(5)
            .array()
        assertTrue(keyScript.data.asList().windowed(teleportsKeys.size).contains(teleportsKeys.asList()))
        teleports = ""
        val homeOnly = served.refresh()
        assertTrue(scripts.all { homeOnly.container(it.archive, it.group) != null })
        assertNull(homeOnly.container(3, 30007), "the Teleports window was removed")
    }

    @Test
    fun `Bestiary adds its pin layer to the stock map without changing the map canvas`() {
        val group = NativeInterface.BESTIARY_MAP
        val layout = """{"groupId":$group,"widgets":[{"fileId":0,"type":0,"parentUid":-1}]}"""
        val served = ServedCache(cache, nativeLayouts = mapOf(group to { layout })) { "" }.refresh()
        val map = BestiaryMapPins.MAP
        val stock = cache.files(3, map)
        val index = ReferenceTable.decode(Container.decompress(checkNotNull(served.container(255, 3))))
        val actual = GroupFiles.split(Container.decompress(checkNotNull(served.container(3, map))),
            index.groups.getValue(map).files)
        assertEquals(stock.keys + (BestiaryMapPins.UID and 0xffff), actual.keys)
        for ((component, bytes) in stock) assertArrayEquals(bytes, actual.getValue(component))
        assertTrue(BestiaryMapPins.groups().all { served.container(it.archive, it.group) != null })
    }

    @Test
    fun `Bestiary and shortcuts preserve the minimap and coexist on every native gameframe`() {
        val map = NativeInterface.BESTIARY_MAP
        val layouts = listOf(map, 30007).associateWith { group ->
            { """{"groupId":$group,"widgets":[{"fileId":0,"type":0,"parentUid":-1}]}""" }
        }
        val served = ServedCache(cache, nativeLayouts = layouts) { "" }.refresh()
        val index = ReferenceTable.decode(Container.decompress(checkNotNull(served.container(255, 3))))
        for (root in listOf(161, 164, 548)) {
            val layer = checkNotNull(BestiaryMinimapPins.layer(cache, root))
            val original = cache.files(3, root)
            val files = GroupFiles.split(Container.decompress(checkNotNull(served.container(3, root))), index.groups.getValue(root).files)
            assertEquals(original.keys + listOf(layer.uid and 0xffff, (layer.uid and 0xffff) + 1), files.keys)
            for ((component, bytes) in original) assertArrayEquals(bytes, files.getValue(component))
            val overlay = files.getValue(layer.uid and 0xffff)
            val minimap = original.getValue(layer.minimap and 0xffff)
            assertArrayEquals(minimap.copyOfRange(4, 18), overlay.copyOfRange(4, 18))
        }
        assertTrue(BestiaryMinimapPins.groups().all { served.container(it.archive, it.group) != null })
        assertTrue(CommandShortcuts.scripts().all { served.container(it.archive, it.group) != null })
    }

    @Test
    fun `greaves are served at their real item ID with the base boot model and wear action`() {
        var body: String? = Files.readString(TestCache.config.root.resolve("server/data/definitions/custom-items.json"))
        val served = ServedCache(cache, customItems = { body }) { "" }
        val native = served.refresh()
        val type = requireNotNull(configFile(native, OBJ_GROUP, GREAVES))
        val base = requireNotNull(configFile(plain, OBJ_GROUP, SEARING_BOOTS))
        val overridden = setOf(2, 3, 15, 65)
        assertArrayEquals(ObjTypes.replaceFields(base, overridden, byteArrayOf()),
            ObjTypes.replaceFields(type, overridden, byteArrayOf()), "the base item model and wear action are unchanged")
        assertTrue(type.toString(DbTypes.CP1252).contains("Sage's greaves\u0000"))
        assertTrue(type.toString(DbTypes.CP1252).contains("Wear\u0000"))
        val obj = served.customObjs.getValue(GREAVES)
        assertEquals(ObjTypes(cache)[SEARING_BOOTS].wearpos, obj.wearpos)
        assertEquals("Greaves that give you blazing speed.", obj.examine)
        assertNull(configFile(native, OBJ_GROUP, DRAGONIC_KATANA), "custom model art isn't served by this resource")

        body = null
        assertSame(native, served.refresh())
        body = "[]"
        assertNull(configFile(served.refresh(), OBJ_GROUP, GREAVES))
        assertTrue(served.customObjs.isEmpty())
    }

    @Test
    fun `tsps unreachable, without LeagueMode or on a plain world serves every world's patches`() {
        val base = ClientCache(cache,
            ClientCachePatches.ALL + CommandShortcuts.patches(cache, commands = false, teleports = false),
            listOf(NativeInterface.actionsScript(), NativeKeyboardFocus.script()) + CommandShortcuts.scripts())
        for (body in listOf(null, "", """{"league":null,"datasets":[]}""")) {
            val served = ServedCache(cache) { body }
            assertArrayEquals(base.masterIndex(), served.refresh().masterIndex(), "for $body")
        }
    }

    @Test
    fun `a league's payload is served, and rebuilt only when it changes`() {
        var body: String? = payload(10)
        val served = ServedCache(cache) { body }
        val first = served.refresh()
        assertEquals(mapOf(1 to 10), EnumDefinition.decode(points(first)).entries)
        assertSame(first, served.refresh(), "the same payload keeps the built cache")
        body = payload(20)
        val second = served.refresh()
        assertNotSame(first, second)
        assertEquals(mapOf(1 to 20), EnumDefinition.decode(points(second)).entries)
        body = null
        assertSame(second, served.refresh(), "tsps gone: what was served stays")
    }

    @Test
    fun `tsps's own sprites are served before and after a league's content`() {
        val sprite = Sprites.encode(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB))
        var body: String? = null
        val served = ServedCache(cache, listOf(NewGroup(SPRITES_ARCHIVE, ADDED_SPRITE, "test-banner", sprite))) { body }
        assertArrayEquals(sprite, Container.decompress(requireNotNull(served.refresh().container(SPRITES_ARCHIVE, ADDED_SPRITE))))
        body = payload(10)
        val league = served.refresh()
        assertEquals(mapOf(1 to 10), EnumDefinition.decode(points(league)).entries)
        assertArrayEquals(sprite, Container.decompress(requireNotNull(league.container(SPRITES_ARCHIVE, ADDED_SPRITE))))
    }

    @Test
    fun `a body that can't be read leaves the cache as it was`() {
        var body: String? = payload(null)
        val served = ServedCache(cache) { body }
        val initial = served.current
        assertArrayEquals(initial.masterIndex(), served.refresh().masterIndex(), "the enum with a null value is left out")
        assertArrayEquals(NativeInterface.actionsScript().data, Container.decompress(
            requireNotNull(initial.container(12, NativeInterface.ACTIONS_SCRIPT))), "widget actions are available even without custom layouts")
        body = payload(10)
        val league = served.refresh()
        val unreadable = listOf(
            "{",
            """{"league":5,"datasets":[{"key":"enumOverrides"}]}""",
            """{"league":5,"datasets":[{"key":"enumOverrides","rows":[{"enumId":$POINTS_ENUM}]}]}""",
        )
        for (next in unreadable) {
            body = next
            assertSame(league, served.refresh(), "for $next")
        }
        body = payload(20)
        assertEquals(mapOf(1 to 20), EnumDefinition.decode(points(served.refresh())).entries, "a readable body after it is served")
    }

    @Test
    fun `league content and archived definitions are read separately, so one failing doesn't hold back the other`() {
        val nextLoc = cache.table(CONFIG_ARCHIVE).groups.getValue(LOC_GROUP).files.last() + 1
        val loc = byteArrayOf(2, 'T'.code.toByte(), 0, 0)
        val archivedLoc = """{"files":[{"kind":"loc","id":$nextLoc,"dataBase64":"${Base64.getEncoder().encodeToString(loc)}"}]}"""
        var body: String? = payload(10)
        var archived: String? = null
        val served = ServedCache(cache, archives = { archived }) { body }
        assertEquals(mapOf(1 to 10), EnumDefinition.decode(points(served.refresh())).entries, "archives unreachable: the league is served")
        body = null
        archived = archivedLoc
        val both = served.refresh()
        assertArrayEquals(loc, configFile(both, LOC_GROUP, nextLoc), "tsps's league content unreachable: the event's loc is served")
        assertEquals(mapOf(1 to 10), EnumDefinition.decode(points(both)).entries, "and the league it last served stays")
        archived = "{"
        body = payload(20)
        val league = served.refresh()
        assertEquals(mapOf(1 to 20), EnumDefinition.decode(points(league)).entries, "archives unreadable: the league's change is served")
        assertArrayEquals(loc, configFile(league, LOC_GROUP, nextLoc), "and the archived loc it last served stays")
        body = "{"
        archived = """{"files":[]}"""
        val ended = served.refresh()
        assertNull(configFile(ended, LOC_GROUP, nextLoc), "league content unreadable: the event's end is served")
        assertEquals(mapOf(1 to 20), EnumDefinition.decode(points(ended)).entries)
    }

    @Test
    fun `a body's league and datasets`() {
        val (league, content) = ServedCache.parse(payload(10))
        assertEquals(5, league)
        assertEquals(listOf(POINTS_ENUM), content.enums.map { it.id })
        assertNull(ServedCache.parse("").first)
    }

    @Test
    fun `a value that isn't an int or a string is left out with its struct param, enum or db column`() {
        val (_, content) = ServedCache.parse(
            """{"league":5,"datasets":[""" +
                """{"key":"structOverrides","rows":[{"structId":1,"params":{"10":5,"11":null,"12":[1]}}]},""" +
                """{"key":"enumOverrides","rows":[{"enumId":$POINTS_ENUM,"valueType":"i","defaultValue":0,"entries":[[1,10],[2,null]]},""" +
                """{"enumId":2,"valueType":"i","defaultValue":{},"entries":[]}]},""" +
                """{"key":"dbRowOverrides","rows":[{"rowId":3,"tableId":118,"columns":{"0":["a"],"1":[1,null],"2":null}}]}]}""",
        )
        assertEquals(mapOf(10 to 5), content.structs.single().params)
        assertEquals(emptyList<Int>(), content.enums.map { it.id })
        assertEquals(mapOf(0 to listOf("a")), content.dbRows.single().columns)
        assertEquals(
            listOf(
                "struct 1: param 11 is null",
                "struct 1: param 12 is [1]",
                "enum $POINTS_ENUM: the value of 2 is null",
                "enum 2: its default is {}",
                "db row 3: column 1 is [1,null]",
                "db row 3: column 2 is null",
            ),
            content.skipped,
        )
    }

    private fun payload(points: Int?) =
        """{"league":5,"datasets":[{"key":"structOverrides","rows":[]},""" +
            """{"key":"enumOverrides","rows":[{"enumId":$POINTS_ENUM,"valueType":"i","defaultValue":0,"entries":[[1,$points]]}]},""" +
            """{"key":"dbRowOverrides","rows":[]}]}"""

    private fun points(client: ClientCache): ByteArray = requireNotNull(configFile(client, ENUM_GROUP, POINTS_ENUM))

    private fun configFile(client: ClientCache, group: Int, file: Int): ByteArray? {
        val index = ReferenceTable.decode(Container.decompress(client.container(DiskStore.MASTER_ARCHIVE, CONFIG_ARCHIVE)!!))
        return GroupFiles.split(Container.decompress(client.container(CONFIG_ARCHIVE, group)!!), index.groups.getValue(group).files)[file]
    }

    private companion object {
        const val CONFIG_ARCHIVE = 2
        const val LOC_GROUP = 6
        const val ENUM_GROUP = 8
        const val OBJ_GROUP = 10
        const val SEARING_BOOTS = 28771
        const val DRAGONIC_KATANA = 50000
        const val GREAVES = 50002
        const val POINTS_ENUM = 2671
        const val SPRITES_ARCHIVE = 8
        const val ADDED_SPRITE = 30_999
    }
}
