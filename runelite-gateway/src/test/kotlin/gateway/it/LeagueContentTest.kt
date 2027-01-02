package gateway.it

import com.google.gson.JsonParser
import gateway.cache.ContentData
import gateway.cache.Container
import gateway.cache.DbTypes
import gateway.cache.DiskStore
import gateway.cache.EnumDefinition
import gateway.cache.GroupFiles
import gateway.cache.ReferenceTable
import gateway.cache.ServedCache
import gateway.cache.StructTypes
import gateway.headless.HeadlessClient
import gateway.headless.TestCache
import gateway.tsps.TspsContent
import net.rsprox.protocol.game.outgoing.model.interfaces.IfOpenSub
import net.rsprox.protocol.game.outgoing.model.misc.client.ServerTickEnd
import net.rsprox.protocol.game.outgoing.model.varp.VarpLarge
import net.rsprox.protocol.game.outgoing.model.varp.VarpSmall
import net.rsprox.protocol.v243.game.incoming.decoder.prot.GameClientProt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * A league world through the gateway: the content data tsps sends its league characters
 * (/api/league-content) comes out of JS5 in the cache, as the browser client applies it. Needs tsps
 * running a league world whose content the cache lacks (for example `league:type` 4, 5 or 9); the task test also
 * needs `DEV_USERNAME`, and completes a task on that account.
 */
class LeagueContentTest {
    private val gateway = LiveGateway.gateway
    private val league: Int?
    private val content: ContentData

    init {
        val (league, content) = ServedCache.parse(TspsContent(TestCache.config.leagueContentUrl)() ?: "")
        this.league = league
        this.content = content
    }

    @Test
    fun `League X serves the full 27 relic lineup and matching buff slots through native JS5`() {
        assumeTrue(league == 9, "requires a League X world")
        val served = Served(LiveGateway.client())
        val enums = served.files(ENUM_GROUP)
        val structs = served.files(StructTypes.STRUCT_GROUP)
        val tiers = EnumDefinition.decode(enums.getValue(204000)).entries
        assertEquals(9, tiers.size)
        val expected = listOf(
            listOf("Power Miner", "Lumberjack", "Animal Wrangler"),
            listOf("Endless Harvest", "Production Prodigy", "Trickster"),
            listOf("Fairy's Flight", "Evil Eye", "Clue Compass"),
            listOf("Banker's Note", "Fire Sale", "Abundance"),
            listOf("Equilibrium", "Farmer's Fortune", "Grimoire"),
            listOf("Treasure Seeker", "Bloodthirsty", "Soul Harvest"),
            listOf("Transmute", "Pocket Kingdom", "Friendly Forager"),
            listOf("Berserker", "Soul Stealer", "Weapon Master"),
            listOf("Executioner", "Flask of Fervour", "Guardian"),
        )
        for ((tier, names) in expected.withIndex()) {
            val choices = EnumDefinition.decode(enums.getValue(204030 + tier)).entries.toSortedMap()
            assertEquals(setOf(1, 2, 3), choices.keys)
            for ((slot, name) in names.withIndex()) {
                val relicId = choices.getValue(slot + 1) as Int
                assertEquals(name, StructTypes.decode(structs.getValue(relicId))[879], "tier ${tier + 1}, slot ${slot + 1}")
                val bit = tier * 3 + slot
                assertEquals(name, StructTypes.decode(structs.getValue(209600 + bit))[1279], "buff bit $bit")
            }
        }
    }

    @Test
    fun `League X awards the inherited Leagues Menu task on a fresh native login`() {
        assumeTrue(league == 9, "requires a League X world")
        val tasks = checkNotNull(catalog(9))
        val position = tasks.indexOfFirst { (id, _) -> id == "open-the-leagues-menu" }
        check(position in 0 until COMPLETION_POSITIONS)
        val served = Served(LiveGateway.client())
        val list = EnumDefinition.decode(served.files(ENUM_GROUP).getValue(TASK_ENUM)).entries
        val row = DbTypes.decodeRow(served.files(DbTypes.ROW_GROUP).getValue(list.getValue(position) as Int))
        assertEquals(listOf(tasks[position].second), row.columns.getValue(NAME_COLUMN).values, "League X serves the inherited task row")
        val name = LiveGateway.newAccount("gwlx")
        LiveGateway.login(name).use { game ->
            var page = game.awaitInterface(378, 558, 677, 679)
            repeat(3) {
                if (page == 677) return@repeat
                when (page) {
                    378 -> game.button(378, 72) // Play on the welcome screen.
                    558 -> {
                        game.sendVarByte(GameClientProt.RESUME_P_STRINGDIALOG.opcode, name.toByteArray(Charsets.US_ASCII) + byteArrayOf(0))
                        game.ticks(TICKS, HashMap())
                        game.button(558, 18) // Set display name after lookup.
                    }
                    679 -> game.button(679, 74) // Confirm the character designer.
                }
                page = game.awaitInterface(378, 558, 677, 679)
            }
            assertEquals(677, page, "the League tutorial opens after character setup")
            game.button(677, 9) // Get Started.
            val varps = HashMap<Int, Int>()
            game.ticks(TICKS, varps)
            val varp = FIRST_COMPLETION_VARP + position / 32
            val mask = 1 shl (position % 32)
            assertEquals(0, (varps[varp] ?: 0) and mask)
            game.button(629, 34) // Open the Leagues tab.
            game.ticks(TICKS, varps)
            assertEquals(mask, (varps[varp] ?: 0) and mask, "the inherited task's completion bit")
        }
    }

    @Test
    fun `League X serves every appended task through native JS5`() {
        assumeTrue(league == 9, "requires a League X world")
        val served = Served(LiveGateway.client())
        val list = EnumDefinition.decode(served.files(ENUM_GROUP).getValue(TASK_ENUM)).entries
        assertEquals(2080, list.size, "the native list includes all 85 appended Raging Echoes tasks")
        val last = content.dbRows.single { it.columns[NAME_COLUMN] == listOf("Obtain 50 Million XP in 3 non-combat skills") }
        assertEquals(last.id, list.getValue(1983), "the final General task retains the last stock bit")
        val echo = content.dbRows.single { it.columns[NAME_COLUMN] == listOf("Defeat 1 unique Echo Boss") }
        assertEquals(echo.id, list.getValue(1984), "the first Echo task starts the extended completion word")
        val selection = TestCache.config.root.resolve("server/plugins/modes/data/league-x-raging-echoes-task-ids.json")
        val ids = JsonParser.parseString(Files.readString(selection)).asJsonObject.getAsJsonArray("ids")
        val ragingEchoes = checkNotNull(catalog(5)).toMap()
        assertEquals(85, ids.size())
        val rows = served.files(DbTypes.ROW_GROUP)
        ids.forEachIndexed { offset, task ->
            val id = task.asString
            val row = DbTypes.decodeRow(rows.getValue(list.getValue(1995 + offset) as Int))
            assertEquals(listOf(ragingEchoes.getValue(id)), row.columns.getValue(NAME_COLUMN).values, id)
        }
        val rumours = content.dbRows.single { it.columns[NAME_COLUMN] == listOf("Complete a Hunter Rumour") }
        val importedSlot = list.entries.single { it.value == rumours.id }.key
        assertTrue(importedSlot >= 1480, "imported task uses a new completion position")
        assertEquals(rumours.columns[NAME_COLUMN],
            DbTypes.decodeRow(rows.getValue(rumours.id)).columns.getValue(NAME_COLUMN).values)
        assertEquals(40, EnumDefinition.decode(served.files(ENUM_GROUP).getValue(2671)).entries.getValue(2))
    }

    private fun HeadlessClient.Game.awaitInterface(vararg ids: Int): Int {
        val opened = mutableSetOf<Int>()
        // Lumbridge's map updates can precede the first interface by several thousand packets.
        for (message in generateSequence(::next).take(25_000).filterIsInstance<IfOpenSub>()) {
            if (message.interfaceId in ids) return message.interfaceId
            opened.add(message.interfaceId)
        }
        error("the client opened $opened while waiting for interfaces ${ids.joinToString()}")
    }

    @Test
    fun `js5 serves every enum, struct and db row of the league's content`() {
        assumeTrue(!content.isEmpty, "tsps runs no league with content (league $league)")
        val served = Served(LiveGateway.client())
        val cacheEnums = TestCache.cache.files(CONFIG_ARCHIVE, ENUM_GROUP)
        val servedEnums = served.files(ENUM_GROUP)
        for (row in content.enums) {
            val enum = EnumDefinition.decode(servedEnums.getValue(row.id))
            assertEquals(row.entries, enum.entries, "entries of enum ${row.id}")
            assertEquals(row.default, enum.default, "default of enum ${row.id}")
            cacheEnums[row.id]?.let { assertEquals(EnumDefinition.decode(it).valueType, enum.valueType, "a cache enum keeps its value type: ${row.id}") }
        }
        val cacheStructs = TestCache.cache.files(CONFIG_ARCHIVE, StructTypes.STRUCT_GROUP)
        for (row in content.structs) {
            val params = StructTypes.decode(served.files(StructTypes.STRUCT_GROUP).getValue(row.id))
            for ((param, value) in row.params) assertEquals(value, params[param], "struct ${row.id} param $param")
            // A param that pointed at a cache enum and now points at a new one: the scripts expect the same types.
            val before = cacheStructs[row.id]?.let(StructTypes::decode) ?: continue
            for ((param, value) in row.params) {
                val old = (before[param] as? Int)?.let(cacheEnums::get)?.let(EnumDefinition::decode) ?: continue
                if (value == before[param] || value !is Int || cacheEnums.containsKey(value)) continue
                // An integer param can point to a struct whose old ID also exists as an enum.
                val replacement = servedEnums[value] ?: continue
                val new = EnumDefinition.decode(replacement)
                assertEquals(old.keyType to old.valueType, new.keyType to new.valueType, "enum $value in struct ${row.id} param $param")
            }
        }
        for (row in content.dbRows) {
            val served = DbTypes.decodeRow(served.files(DbTypes.ROW_GROUP).getValue(row.id))
            assertEquals(row.table, served.table)
            assertEquals(row.columns, served.columns.mapValues { it.value.values }, "db row ${row.id}")
        }
    }

    @Test
    fun `a task tsps completes sets the bit of its own row in the list js5 serves`() {
        val tasks = league?.let(::catalog)
        assumeTrue(tasks != null, "tsps runs no league whose task list the cache lacks (league $league)")
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "DEV_USERNAME isn't set; ::leaguetask is a developer command")
        val served = Served(LiveGateway.client())
        val list = EnumDefinition.decode(served.files(ENUM_GROUP).getValue(TASK_ENUM)).entries
        LiveGateway.login(developer!!).use { game ->
            val varps = HashMap<Int, Int>()
            game.ticks(LOGIN_TICKS, varps)
            val done = { position: Int -> (varps[FIRST_COMPLETION_VARP + position / 32] ?: 0) ushr (position % 32) and 1 == 1 }
            val position = tasks!!.indices.firstOrNull { it < COMPLETION_POSITIONS && !done(it) }
            assumeTrue(position != null, "$developer has every task of the first completion varps")
            val (id, name) = tasks[position!!]
            game.command("leaguetask $id")
            game.ticks(TICKS, varps)
            assertEquals(true, done(position), "the completion bit of $id at $position")
            val row = DbTypes.decodeRow(served.files(DbTypes.ROW_GROUP).getValue(list.getValue(position) as Int))
            assertEquals(listOf(name), row.columns.getValue(NAME_COLUMN).values, "the row the list draws at $position")
        }
    }

    /**
     * The config archive as the gateway's JS5 serves it. Like the client, it asks for the master index
     * first: that request brings the served cache up to date (waiting out the startup read of tsps's
     * content), so the index and the groups after it agree.
     */
    private class Served(private val client: HeadlessClient) {
        private val index =
            client.js5(DiskStore.MASTER_ARCHIVE, DiskStore.MASTER_ARCHIVE).let {
                ReferenceTable.decode(Container.decompress(client.js5(DiskStore.MASTER_ARCHIVE, CONFIG_ARCHIVE)))
            }
        private val groups = HashMap<Int, Map<Int, ByteArray>>()

        fun files(group: Int): Map<Int, ByteArray> =
            groups.getOrPut(group) { GroupFiles.split(Container.decompress(client.js5(CONFIG_ARCHIVE, group)), index.groups.getValue(group).files) }
    }

    /** A league's tasks (id, name) in list order, where its position is its completion bit; null when the cache carries its list. */
    private fun catalog(league: Int): List<Pair<String, String>>? {
        val data = TestCache.config.root.resolve("server/plugins/modes/data")
        val variants = JsonParser.parseString(Files.readString(data.resolve("league-variants.json"))).asJsonObject
        val rulesType = variants.getAsJsonObject(league.toString())?.get("baseType")?.asInt ?: league
        val json = JsonParser.parseString(Files.readString(data.resolve("league-tasks.json"))).asJsonObject
        val catalog = json.getAsJsonObject("leagues").getAsJsonObject(rulesType.toString()) ?: return null
        if (catalog.get("fromCache")?.asBoolean == true) return null
        return catalog.getAsJsonArray("tasks").map { it.asJsonObject.let { task -> task.get("id").asString to task.get("name").asString } }
    }

    /** Reads [count] ticks, keeping the varps they set. */
    private fun HeadlessClient.Game.ticks(count: Int, varps: MutableMap<Int, Int>) {
        var seen = 0
        while (seen < count) {
            when (val message = next() ?: error("stream ended")) {
                is ServerTickEnd -> seen++
                is VarpSmall -> varps[message.id] = message.value
                is VarpLarge -> varps[message.id] = message.value
            }
        }
    }

    private companion object {
        const val CONFIG_ARCHIVE = 2
        const val ENUM_GROUP = 8
        const val LOGIN_TICKS = 6
        const val TICKS = 3

        /** league-task-list.json: the task enum, the name column, and varps 2616-2631 for the bits of positions 0-511. */
        const val TASK_ENUM = 5950
        const val NAME_COLUMN = 0
        const val FIRST_COMPLETION_VARP = 2616
        const val COMPLETION_POSITIONS = 512
    }
}
