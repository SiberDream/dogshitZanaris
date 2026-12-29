package gateway.it

import gateway.headless.HeadlessClient
import net.rsprox.protocol.game.outgoing.model.interfaces.IfCloseSub
import net.rsprox.protocol.game.outgoing.model.interfaces.IfOpenSub
import net.rsprox.protocol.game.outgoing.model.interfaces.IfSetObject
import net.rsprox.protocol.game.outgoing.model.logout.Logout
import net.rsprox.protocol.game.outgoing.model.map.RebuildLoginV2
import net.rsprox.protocol.game.outgoing.model.map.RebuildNormalV3
import net.rsprox.protocol.game.outgoing.model.misc.client.ServerTickEnd
import net.rsprox.protocol.game.outgoing.model.misc.player.UpdateStatV2
import net.rsprox.protocol.game.outgoing.model.varp.VarpLarge
import net.rsprox.protocol.game.outgoing.model.varp.VarpSmall
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import gateway.cache.InterfaceComponents
import gateway.cache.BestiaryMapPins
import gateway.cache.BestiaryMinimapPins
import gateway.cache.NativeInterface
import gateway.cache.NativeList
import gateway.cache.NativeTooltip
import gateway.cache.CommandsWindow
import gateway.cache.Container
import gateway.cache.GroupFiles
import gateway.cache.ObjTypes
import gateway.cache.ReferenceTable
import gateway.cache.ServedCache
import gateway.cache.VarTypes
import gateway.headless.TestCache
import gateway.tsps.TspsContent
import net.rsprox.protocol.game.outgoing.model.interfaces.IfSetText
import net.rsprox.protocol.game.outgoing.model.inv.UpdateInvFull
import net.rsprox.protocol.game.outgoing.model.inv.UpdateInvPartial
import net.rsprox.protocol.game.outgoing.model.misc.player.MessageGame
import net.rsprox.protocol.game.outgoing.model.misc.player.RunClientScript
import net.rsprox.protocol.v243.game.incoming.decoder.prot.GameClientProt
import java.nio.ByteBuffer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assumptions.assumeTrue

/** M4: the gameframe, stats and varps after login, the run orb and the logout button. */
class M4InterfacesTest {
    private val modulus = LiveGateway.gateway.rsa.modulus

    @Test
    fun `login mounts the gameframe and sends stats and varps`() {
        login().use { game ->
            game.expect<RebuildLoginV2>()
            val messages = game.until(TICKS)
            val mounted = messages.filterIsInstance<IfOpenSub>().map { it.interfaceId }.toSet()
            assertTrue(INVENTORY in mounted && EQUIPMENT in mounted && SKILLS in mounted, "mounted $mounted")
            assertTrue(messages.filterIsInstance<UpdateStatV2>().size >= SKILL_COUNT)
            assertTrue(messages.any { it is VarpSmall || it is VarpLarge })
        }
    }

    @Test
    fun `login only touches components the client has`() {
        // The official client throws on a widget message for a component it doesn't have (tsps
        // still sends some 317-style flat ids); the headless client doesn't check, so this does.
        val components = InterfaceComponents(TestCache.cache)
        login().use { game ->
            val missing =
                game.until(TICKS).mapNotNull { message ->
                    val ids = message.javaClass.methods.associateBy { it.name }
                    val group = ids["getInterfaceId"]?.takeIf { message !is IfOpenSub } ?: return@mapNotNull null
                    val component = ids["getComponentId"] ?: return@mapNotNull null
                    val at = group.invoke(message) as Int to component.invoke(message) as Int
                    // -1:-1 is an inventory with no component, which is valid.
                    if (at.first == -1 || components.exists(at.first, at.second)) null else "${message.javaClass.simpleName} ${at.first}:${at.second}"
                }
            assertEquals(emptyList<String>(), missing)
        }
    }

    @Test
    fun `the chatbox shows the player's name`() {
        login().use { game ->
            game.expect<RebuildLoginV2>()
            // Script 223 writes "You must set a name before you can chat." unless this is 1.
            val bit = requireNotNull(VarTypes(TestCache.cache).varbit(NAME_SET_VARBIT))
            val value =
                game.until(TICKS).mapNotNull {
                    when (it) {
                        is VarpSmall -> if (it.id == bit.varp) it.value else null
                        is VarpLarge -> if (it.id == bit.varp) it.value else null
                        else -> null
                    }
                }.lastOrNull()
            assertEquals(1, value?.let { (it ushr bit.lsb) and 1 }, "varp ${bit.varp} = $value")
        }
    }

    @Test
    fun `the run orb toggles run`() {
        login().use { game ->
            game.expect<RebuildLoginV2>()
            val before = game.until(TICKS).lastRunVarp() ?: 0
            game.button(ORBS, RUN_ORB)
            assertEquals(1 - before, game.until(TICKS).lastRunVarp())
        }
    }

    @Test
    fun `the logout button logs out`() {
        login().use { game ->
            game.expect<RebuildLoginV2>()
            game.until(TICKS)
            game.button(LOGOUT_TAB, LOGOUT_BUTTON)
            game.expect<Logout>(limit = 2_000)
        }
    }

    @Test
    fun `commands opens a native modal with the shared layout and a prefilled search`() {
        val client = LiveGateway.client()
        client.js5(255, 255)
        val index = ReferenceTable.decode(Container.decompress(client.js5(255, 3)))
        val group = index.groups.getValue(CommandsWindow.GROUP)
        val files = GroupFiles.split(Container.decompress(client.js5(3, CommandsWindow.GROUP)), group.files)
        assertEquals((0..CommandsWindow.QUERY).toSet(), files.keys)
        assertTrue(files.values.all { it.first() == (-1).toByte() }, "IF3 widget headers")
        assertEquals(4.toByte(), files.getValue(CommandsWindow.INPUT)[1])
        for (script in CommandsWindow.INIT..CommandsWindow.LABEL) {
            val data = Container.decompress(client.js5(12, script))
            assertEquals(0.toByte(), data.first(), "native script header for $script")
        }

        login().use { game ->
            game.until(TICKS)
            game.closeModal()
            game.until(TICKS)
            game.command("commands leagues")
            val opened = game.until(TICKS)
            assertTrue(opened.any { it is IfOpenSub && it.interfaceId == CommandsWindow.GROUP })
            val text = opened.filterIsInstance<IfSetText>().filter { it.interfaceId == CommandsWindow.GROUP }
                .associate { it.componentId to it.text }
            assertEquals("leagues", text[CommandsWindow.QUERY])
            val rows = text.getValue(CommandsWindow.DATA).lineSequence().filter(String::isNotEmpty).toList()
            assertTrue(rows.any { it.startsWith("::commands -") })
            val staffRows = rows.filter { it.substringBefore(' ') in setOf("::item", "::items", "::npc", "::npcs") }
            assertTrue(staffRows.isEmpty(), "ordinary players receive only their own command list, unexpected rows: $staffRows")
            val scripts = opened.filterIsInstance<RunClientScript>().map { it.id }
            assertEquals(listOf(227, CommandsWindow.INIT, CommandsWindow.RENDER), scripts.filter {
                it == 227 || it == CommandsWindow.INIT || it == CommandsWindow.RENDER
            }.takeLast(3))

            game.closeModal()
            assertTrue(game.until(TICKS).any { it is IfCloseSub }, "client close reaches TSPS and closes the modal")
            game.command("commands")
            val reopened = game.until(TICKS)
            assertTrue(reopened.any { it is IfOpenSub && it.interfaceId == CommandsWindow.GROUP })
            assertTrue(reopened.any { it is IfSetText && it.interfaceId == CommandsWindow.GROUP &&
                it.componentId == CommandsWindow.QUERY && it.text.isEmpty() })
        }
    }

    @Test
    fun `native max hits serves its own widgets and receives live values`() {
        val client = LiveGateway.client()
        client.js5(255, 255)
        val index = ReferenceTable.decode(Container.decompress(client.js5(255, 3)))
        for (group in listOf(30008, 30009, 30011, 30224)) assertTrue(group in index.groups, "missing group $group")
        for (group in listOf(30008, 30009)) {
            val files = GroupFiles.split(Container.decompress(client.js5(3, group)), index.groups.getValue(group).files)
            val root = ByteBuffer.wrap(files.getValue(0))
            assertEquals(490, root.getShort(8).toInt(), "group $group fits the fixed-width gameframe")
        }
        loginReady().use { game ->
            game.command("maxhits")
            val hits = game.until(TICKS)
            assertTrue(hits.any { it is IfOpenSub && it.interfaceId == 30008 })
            assertTrue(hits.any { it is RunClientScript && it.id == 30010 && it.values.first() == ((30008 shl 16) or 31) })
            assertTrue(hits.any { it is IfSetText && it.interfaceId == 30008 && it.text.startsWith("Max hit: ") })
            game.closeModal()
            assertTrue(game.until(TICKS).any { it is IfCloseSub })
        }
    }

    @Test
    fun `native teleports filters rows and selects the destination shown`() {
        LiveGateway.client().js5(255, 255)
        loginReady().use { game ->
            game.command("teleports")
            val initial = game.until(TICKS)
            assertTrue(initial.any { it is IfOpenSub && it.interfaceId == 30007 })
            val query = "tsps-native-window:30007:q:lumbridge:"
            game.command(query)
            val filtered = game.until(TICKS)
            val rows = filtered.filterIsInstance<RunClientScript>().filter { it.id == 30014 }
                .filter { it.values.filterIsInstance<String>()[2].startsWith("tsps-native-window:30007:r:") }
            val initialRows = initial.filterIsInstance<RunClientScript>().count { it.id == 30014 }
            assertTrue(rows.isNotEmpty() && rows.size < initialRows,
                "initial $initialRows, filtered ${rows.size}, status ${filtered.filterIsInstance<IfSetText>().filter { it.interfaceId == 30007 }}")
            assertTrue(filtered.filterIsInstance<RunClientScript>().any { it.id == 30013 && it.values.last() == 0x3a3125 },
                "destination rows use the hover colour from the TSPS layout")
            val lumbridge = rows.first { it.values.filterIsInstance<String>()[1].contains("Lumbridge") }
            val click = lumbridge.values.filterIsInstance<String>()[2] + "1"
            game.command(click)
            assertTrue(game.until(TICKS).any { it is IfSetText && it.interfaceId == 30007 &&
                it.componentId == 10 && it.text.contains("Lumbridge") })
        }
    }

    @Test
    fun `native teleports scroll the full catalogue and keep favourites and recent arrivals`() {
        val group = 30007
        LiveGateway.client().js5(255, 255)
        loginReady().use { game ->
            fun rows(packets: List<*>) = packets.filterIsInstance<RunClientScript>().filter { it.id == NativeList.TEXT }
                .map { it.values.filterIsInstance<String>() }
            game.command("teleports")
            val initial = game.until(TICKS)
            val firstRows = rows(initial)
            assertTrue(firstRows.size in 1..12, "only visible rows plus overscan should be mounted")
            assertTrue(initial.filterIsInstance<RunClientScript>().any {
                it.id == NativeInterface.SCROLL_SCRIPT && (it.values.last() as Int) > 2_000
            }, "the scrollbar keeps the full catalogue extent")
            game.command("tsps-native-window:$group:v:258:204:50")
            val scrolled = rows(game.until(TICKS))
            assertTrue(scrolled.isNotEmpty() && scrolled.none { row -> firstRows.any { it[0] == row[0] } })

            game.command("tsps-native-window:$group:q:varrock:")
            val varrock = rows(game.until(TICKS)).single { it[1] == "Varrock" }
            game.command(varrock[2] + "1")
            assertTrue(game.until(TICKS).any { it is IfSetText && it.interfaceId == group && it.componentId == 10 && it.text == "Varrock" })
            game.button(group, 17) // Favourite
            assertTrue(game.until(TICKS).any { it is IfSetText && it.interfaceId == group && it.componentId == 18 && it.text == "Unfavourite" })
            game.button(group, 20) // Saved
            val saved = rows(game.until(TICKS))
            assertTrue(saved.any { it[0].contains("Favourites") })
            val target = saved.single { it[1] == "Varrock" }
            game.command(target[2] + "2") // Direct Teleport menu action
            val arrival = game.until(TICKS * 3)
            assertTrue(arrival.any { it is IfCloseSub })
            assertTrue(arrival.filterIsInstance<RebuildNormalV3>().any { it.zoneX == 3213 / 8 && it.zoneZ == 3424 / 8 },
                "travelling from Lumbridge rebuilds the scene around Varrock")

            game.command("teleports")
            val history = rows(game.until(TICKS))
            assertTrue(history.any { it[0].contains("Recent") })
            game.command(history.first { it[1] == "Varrock" }[2] + "3") // Remove the favourite
            val recent = rows(game.until(TICKS))
            assertTrue(recent.none { it[0].contains("Favourites") })
            assertTrue(recent.any { it[0].contains("Recent") } && recent.count { it[1] == "Varrock" } == 1)
        }
    }

    @Test
    fun `native grouping switches tabs and shows the selected group's actions`() {
        LiveGateway.client().js5(255, 255)
        loginReady().use { game ->
            game.command("group")
            val initial = game.until(TICKS)
            assertTrue(initial.any { it is IfOpenSub && it.interfaceId == 30020 })
            val form = initial.filterIsInstance<RunClientScript>().first {
                it.id == 30014 && it.values.filterIsInstance<String>()[1] == "Form a group"
            }
            game.command(form.values.filterIsInstance<String>()[2] + "1")
            assertTrue(game.until(TICKS).any { it is IfSetText && it.interfaceId == 30020 &&
                it.componentId == 15 && it.text == "Create" })
            game.button(30020, 21)
            val tabs = game.until(TICKS)
            assertTrue(tabs.any { it is IfSetText && it.interfaceId == 30020 &&
                it.componentId == 31 && it.text == "<col=ffffff>Invites</col>" })
            assertTrue(tabs.any { it is RunClientScript && it.id == 31082 && it.values == listOf(0) },
                "clicking a tab releases the search field's focus")
        }
    }

    @Test
    fun `native grouping creates invites accepts and removes a test group through its windows`() {
        val group = 30020
        val leaderName = LiveGateway.newAccount("gwlead")
        val memberName = LiveGateway.newAccount("gwjoin")
        fun rows(packets: List<*>) = packets.filterIsInstance<RunClientScript>().filter { it.id == NativeList.TEXT }
            .map { it.values.filterIsInstance<String>() }
        fun select(game: HeadlessClient.Game, packets: List<*>, name: String) {
            val row = rows(packets).single { it[1].equals(name, ignoreCase = true) && it[2].isNotEmpty() }
            game.command(row[2] + "1")
        }
        // Each client accumulates ticks while the other is being driven. Wait for the reply,
        // since a fixed number of ticks can stop in the previous account's backlog.
        fun waitFor(game: HeadlessClient.Game, description: String, received: (List<*>) -> Boolean): List<*> {
            repeat(32) {
                val tick = game.until(1)
                if (received(tick)) return tick
            }
            error("Did not receive $description")
        }
        fun waitForRow(game: HeadlessClient.Game, name: String) = waitFor(game, "row $name") { packets ->
            rows(packets).any { it[1].equals(name, ignoreCase = true) && it[2].isNotEmpty() }
        }
        fun buttonText(packets: List<*>, component: Int, text: String) = packets.filterIsInstance<IfSetText>()
            .any { it.interfaceId == group && it.componentId == component && it.text == text }
        fun waitForButton(game: HeadlessClient.Game, component: Int, text: String) =
            waitFor(game, "button $text") { buttonText(it, component, text) }
        fun waitForMembers(game: HeadlessClient.Game, size: Int) = waitFor(game, "$size group members") { packets ->
            rows(packets).any { it[0].contains("Members ($size/5)") }
        }
        LiveGateway.client().js5(255, 255)
        loginReady(leaderName).use { leader ->
            loginReady(memberName).use { member ->
                var formed = false
                try {
                    leader.command("group")
                    select(leader, waitForRow(leader, "Form a group"), "Form a group")
                    waitForButton(leader, 15, "Create")
                    leader.button(group, 14)
                    formed = true
                    waitForMembers(leader, 1)

                    leader.button(group, 22) // Find.
                    waitForButton(leader, 32, "<col=ffffff>Find</col>")
                    leader.command("tsps-native-window:$group:q:$memberName:")
                    select(leader, waitForRow(leader, memberName), memberName)
                    waitForButton(leader, 15, "Invite")
                    leader.button(group, 14)
                    waitFor(member, "the invitation") { packets -> packets.filterIsInstance<MessageGame>().any { it.message.contains("invited you") } }

                    leader.button(group, 20) // Keep Group open to observe the member joining.
                    waitForMembers(leader, 1)
                    member.command("group")
                    val invites = waitForRow(member, "$leaderName's group")
                    assertTrue(buttonText(invites, 31, "<col=ffffff>Invites</col>"))
                    select(member, invites, "$leaderName's group")
                    waitForButton(member, 15, "Accept")
                    member.button(group, 14)
                    waitFor(member, "joining the group") { packets -> packets.filterIsInstance<MessageGame>().any { it.message.contains("You have joined") } }
                    val updated = rows(waitForMembers(leader, 2))
                    assertTrue(updated.any { it[1].equals(memberName, ignoreCase = true) && "invited" !in it[0] })

                    member.button(group, 20)
                    select(member, waitForRow(member, memberName), memberName)
                    waitForButton(member, 15, "Leave")
                    member.button(group, 14)
                    val remaining = waitForMembers(leader, 1)
                    select(leader, remaining, leaderName)
                    waitForButton(leader, 17, "Disband")
                    leader.button(group, 16)
                    waitForRow(leader, "Form a group")
                    formed = false
                } finally {
                    if (formed) runCatching { leader.command("group disband"); leader.until(TICKS) }
                }
            }
        }
    }

    @Test
    fun `native Bots searches and inspects a plan with compact scroll heights`() {
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires an isolated test developer")
        val group = 30127
        LiveGateway.client().js5(255, 255)
        loginReady(checkNotNull(developer)).use { game ->
            game.command("bots")
            val opened = game.until(TICKS)
            assertTrue(opened.any { it is IfOpenSub && it.interfaceId == group })
            game.command("tsps-native-window:$group:q:Castle Wars solo:")
            val filtered = game.until(TICKS)
            val row = filtered.filterIsInstance<IfSetText>().singleOrNull {
                it.interfaceId == group && it.componentId in 294..357 && it.text == "Castle Wars solo"
            } ?: error("Bots search returned ${filtered.filterIsInstance<IfSetText>().map { it.componentId to it.text }}; " +
                "initial rows ${opened.filterIsInstance<IfSetText>().filter { it.componentId in 294..357 }.map { it.text }}")
            assertTrue(filtered.any { it is RunClientScript && it.id == NativeInterface.SCROLL_SCRIPT && it.values.last() == 180 },
                "the native list uses its compact viewport height after filtering")
            game.button(group, 38 + row.componentId - 294)
            assertTrue(game.until(TICKS).any { it is IfSetText && it.interfaceId == group &&
                it.componentId == 422 && it.text == "Castle Wars solo" })
            game.button(group, 24)
            assertTrue(game.until(TICKS).any { it is IfSetText && it.interfaceId == group &&
                it.componentId == 422 && (it.text == "Nothing runs" || it.text.endsWith(" running")) })
        }
    }

    @Test
    fun `command windows mount on the native modal and close without dropping the session`() {
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires an isolated test developer")
        LiveGateway.client().js5(255, 255)
        loginReady(checkNotNull(developer)).use { game ->
            game.closeModal()
            game.until(TICKS)
            for ((command, group) in listOf(
                "shops" to 30009, "maxhits" to 30008, "bots" to 30127, "admin" to 30022,
                "settings" to 134, "keybinds" to 121, "house" to 370, "leagueshop" to 658, "cwar 24 36" to 30026,
            )) {
                game.command(command)
                val opened = game.until(TICKS)
                assertTrue(opened.any { it is IfOpenSub && it.interfaceId == group },
                    "::$command opens $group, messages: ${opened.filterIsInstance<MessageGame>().map { it.message }}")
                if (command == "shops") {
                    assertTrue(opened.any { it is IfSetText && it.interfaceId == group && it.text == "Browse shops" })
                    val anotherShop = opened.filterIsInstance<IfSetText>().last {
                        it.interfaceId == group && it.componentId in 100..131 && it.text.isNotBlank() && !it.text.startsWith("<col=")
                    }
                    game.button(group, 7)
                    assertTrue(game.until(TICKS).any { it is IfSetText && it.interfaceId == group && it.text == "Back to shop" })
                    game.button(group, anotherShop.componentId)
                    val selected = game.until(TICKS)
                    assertTrue(selected.any { it is RunClientScript && it.id == 1074 &&
                        it.values.filterIsInstance<String>().any { title -> anotherShop.text in title } })
                    assertTrue(selected.any { it is IfSetText && it.interfaceId == group && it.text == "Browse shops" })
                    val notedText = (opened + selected).filterIsInstance<IfSetText>().last {
                        it.interfaceId == group && it.componentId == 6
                    }.text
                    repeat(2) { flip ->
                        game.button(group, 6)
                        val noted = game.until(TICKS).filterIsInstance<IfSetText>().single {
                            it.interfaceId == group && it.componentId == 6
                        }.text
                        assertEquals(flip == 1, noted == notedText)
                    }
                }
                game.closeModal()
                assertTrue(game.until(TICKS).any { it is IfCloseSub }, "::$command closes the modal")
            }
        }
    }

    @Test
    fun `staff opens the native journal and closes from its own button`() {
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires an isolated test developer")
        loginReady(checkNotNull(developer)).use { game ->
            game.closeModal()
            game.until(TICKS)
            game.command("staff")
            val staff = game.until(TICKS)
            assertTrue(staff.any { it is IfOpenSub && it.interfaceId == 119 }, "::staff opens the native journal")
            val staffText = staff.filterIsInstance<IfSetText>().filter { it.interfaceId == 119 }
            assertTrue(staffText.any { it.componentId == 5 && "Online staff" in it.text })
            assertTrue(staffText.any { it.componentId >= 11 && developer in it.text })
            game.button(119, 8)
            assertTrue(game.until(TICKS).any { it is IfCloseSub }, "the native journal closes from its own button")
        }
    }

    @Test
    fun `native custom summary shows character stats and opens its command shortcuts`() {
        val group = 30015
        val base = "http://127.0.0.1:${TestCache.config.websocketPort}/api/interfaces"
        assumeTrue(!TspsContent("$base/$group")().isNullOrBlank(), "requires CustomCharacterSummary")
        val player = LiveGateway.newAccount("gwcard")
        fun labels(packets: List<*>, component: Int) = packets.filterIsInstance<IfSetText>()
            .filter { it.interfaceId == group && it.componentId == component }.map { it.text }
        LiveGateway.client().js5(255, 255)
        loginReady(player).use { game ->
            game.button(629, 2) // Character Summary in the side journal.
            val summary = game.until(TICKS)
            assertTrue(summary.any { it is IfOpenSub && it.interfaceId == group })
            assertTrue(labels(summary, 1).any { it.equals(player, ignoreCase = true) })
            assertTrue(labels(summary, 29).any { it.startsWith("Current task:") })
            assertTrue(labels(summary, 35).any { it.startsWith("Bank total value:") })
            assertTrue(summary.any { it is RunClientScript && it.id == NativeInterface.SCROLL_SCRIPT &&
                it.values.first() == ((group shl 16) or 6) })
            val positions = summary.filterIsInstance<RunClientScript>().filter { it.id == NativeInterface.POSITION_SCRIPT }
            assertTrue(positions.any { it.values == listOf((group shl 16) or 12, -30, 28, 1, 0) },
                "Teleports stays left of the centre of the sidebar")
            assertTrue(positions.any { it.values == listOf((group shl 16) or 14, 30, 28, 1, 0) },
                "Commands stays right of the centre of the sidebar")

            game.button(group, 14) // Commands caption.
            assertTrue(game.until(TICKS).any { it is IfOpenSub && it.interfaceId == 30004 })
            game.closeModal()
            game.until(TICKS)
            game.button(group, 12) // Teleports caption, on the same summary.
            assertTrue(game.until(TICKS).any { it is IfOpenSub && it.interfaceId == 30007 })
            game.closeModal()
            game.until(TICKS)

            game.button(group, 15) // Combat XP caption.
            assertTrue(labels(game.until(TICKS), 15).any { it.contains(">Off<") })
            game.button(group, 15)
            assertTrue(labels(game.until(TICKS), 15).any { it.contains(">On<") })
        }
    }

    @Test
    fun `native presets preview a kit save a custom slot and reopen it through kits`() {
        val config = TestCache.config
        val (league) = ServedCache.parse(TspsContent(config.leagueContentUrl)().orEmpty())
        assumeTrue(league == null, "requires a non-league character")
        val group = 30003
        assumeTrue(!TspsContent("http://127.0.0.1:${config.websocketPort}/api/interfaces/$group")().isNullOrBlank(),
            "requires the PvP Mode plugin")
        fun labels(packets: List<*>, component: Int) = packets.filterIsInstance<IfSetText>()
            .filter { it.interfaceId == group && it.componentId == component }.map { it.text }
        LiveGateway.client().js5(255, 255)
        loginReady().use { game ->
            game.closeModal()
            game.until(TICKS)
            game.command("presets")
            val opened = game.until(TICKS)
            assertTrue(opened.any { it is IfOpenSub && it.interfaceId == group },
                "presets opens: ${opened.filterIsInstance<MessageGame>().map { it.message }}")
            val kit = opened.filterIsInstance<IfSetText>().first {
                it.interfaceId == group && it.componentId in 201..217 && it.text.isNotBlank()
            }
            val kitName = kit.text.substringAfter('>').substringBefore('<')
            game.button(group, kit.componentId)
            val sheet = game.until(TICKS)
            assertTrue(kitName in labels(sheet, 30), "selecting $kitName updated title ${labels(sheet, 30)}")
            assertTrue(labels(opened + sheet, 31).lastOrNull()?.startsWith("Spellbook:") == true)
            assertTrue(sheet.filterIsInstance<net.rsprox.protocol.game.outgoing.model.interfaces.IfSetObject>()
                .any { it.interfaceId == group && it.componentId in 180..193 && it.obj != 0xffff })

            game.button(group, 43)
            assertTrue(labels(game.until(TICKS), 93).any { it.contains(">off<") })
            game.button(group, 43)
            assertTrue(labels(game.until(TICKS), 93).any { it.contains(">on<") })

            game.button(group, 41)
            assertTrue(game.until(TICKS).filterIsInstance<RunClientScript>().any { it.id == 110 &&
                it.values.any { value -> value.toString().contains("Enter a name for your preset") } })
            game.sendVarByte(GameClientProt.RESUME_P_STRINGDIALOG.opcode, "Native Test".toByteArray(Charsets.US_ASCII) + byteArrayOf(0))
            val saved = game.until(TICKS)
            assertTrue("Native Test" in labels(saved, 30))
            assertTrue(labels(saved, 218).any { it.contains("Native Test") })
            game.closeModal()
            game.until(TICKS)
            game.command("kits")
            val reopened = game.until(TICKS)
            assertTrue(reopened.any { it is IfOpenSub && it.interfaceId == group })
            assertTrue("Native Test" in labels(reopened, 30))
            assertTrue("Overwrite slot" in labels(reopened, 91))
        }
    }

    @Test
    fun `a plain PvP world opens the trading and preset command windows on RuneLite`() {
        val config = TestCache.config
        val (league) = ServedCache.parse(TspsContent(config.leagueContentUrl)().orEmpty())
        assumeTrue(league == null, "requires a non-league character")
        val base = "http://127.0.0.1:${config.websocketPort}/api/interfaces"
        assumeTrue(!TspsContent("$base/30003")().isNullOrBlank(), "requires the PvP Mode plugin")
        LiveGateway.client().js5(255, 255)
        loginReady().use { game ->
            game.closeModal()
            game.until(TICKS)
            for ((command, group) in listOf("ge" to 465, "gecollect" to 402, "presets" to 30003, "kits" to 30003)) {
                game.command(command)
                val opened = game.until(TICKS)
                assertTrue(opened.any { it is IfOpenSub && it.interfaceId == group },
                    "::$command opens $group, messages: ${opened.filterIsInstance<MessageGame>().map { it.message }}")
                game.closeModal()
                assertTrue(game.until(TICKS).any { it is IfCloseSub }, "::$command closes the modal")
            }
        }
    }

    @Test
    fun `native Admin map picks a tile and teleports the selected test character`() {
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires an isolated test developer")
        val group = 30022
        LiveGateway.client().js5(255, 255)
        loginReady(checkNotNull(developer)).use { game ->
            game.command("admin")
            assertTrue(game.until(TICKS).any { it is IfOpenSub && it.interfaceId == group })
            game.button(group, 21) // Teleports
            game.until(TICKS)
            game.button(group, 534) // Teleport to map location
            val map = game.until(TICKS)
            val opened = map.filterIsInstance<IfOpenSub>().single { it.interfaceId == 595 }
            assertTrue(map.filterIsInstance<MessageGame>().any { it.message.contains("click a tile to teleport") })

            game.worldMapClick(3222, 3218)
            val result = game.until(TICKS * 2)
            assertTrue(result.filterIsInstance<IfCloseSub>().any { it.combinedId == opened.destinationCombinedId })
            assertTrue(result.filterIsInstance<MessageGame>().any { it.message.contains("to 3222, 3218, 0") })
            game.button(group, 20) // Players, with the same Admin modal still mounted
            assertTrue(game.until(TICKS).any { it is IfSetText && it.interfaceId == group &&
                it.componentId == 30 && it.text == "<col=ffffff>Players</col>" })
        }
    }

    @Test
    fun `native Admin inventory updates slot menus and moves stacks through native actions`() {
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires an isolated test developer")
        val group = 30022
        val arrow = 882
        fun item(packets: List<*>, component: Int, id: Int, amount: Int) = packets.filterIsInstance<IfSetObject>()
            .any { it.interfaceId == group && it.componentId == component && it.obj == id && it.count == amount }
        fun menu(packets: List<*>, component: Int) = packets.filterIsInstance<RunClientScript>()
            .last { it.id == NativeInterface.ACTIONS_SCRIPT && it.values.first() == ((group shl 16) or component) }
            .values.filterIsInstance<String>().filter { it.isNotEmpty() }
        LiveGateway.client().js5(255, 255)
        loginReady(checkNotNull(developer)).use { game ->
            game.command("admin")
            assertTrue(game.until(TICKS).any { it is IfOpenSub && it.interfaceId == group })
            game.button(group, 23) // Player editor.
            game.until(TICKS)
            game.button(group, 503) // Inventory.
            val inventory = game.until(TICKS)
            val empty = inventory.filterIsInstance<IfSetObject>().filter {
                it.interfaceId == group && it.componentId in 2000..2027 && it.obj == 0xffff
            }.map { it.componentId }.distinct()
            assertTrue(empty.size >= 2, "the test account needs two empty inventory slots")
            val (source, destination) = empty.takeLast(2)
            assertTrue(menu(inventory, source).single().startsWith("Add item"))

            game.button(group, source)
            game.until(TICKS)
            game.command("tsps-native-window:$group:q:$arrow:")
            val result = game.until(TICKS * 2).filterIsInstance<RunClientScript>().filter { it.id == NativeList.TEXT }
                .map { it.values.filterIsInstance<String>() }.first { it[1] == "Bronze arrow" }
            game.command(result[2] + "1")
            game.until(TICKS)
            game.button(group, 41) // Add quantity.
            assertTrue(game.until(TICKS).any { it is RunClientScript && it.id == 108 })
            game.resumeCount(25)
            val filled = game.until(TICKS * 2)
            assertTrue(item(filled, source, arrow, 25))
            assertEquals(listOf("Set quantity", "Add quantity", "Remove quantity", "Remove stack"),
                menu(filled, source).map { it.removeSuffix(" Bronze arrow") })

            game.drag(group, source, 0xffff, arrow, group, destination, 0xffff, 0xffff)
            val moved = game.until(TICKS * 2)
            assertTrue(item(moved, source, 0xffff, 0) && item(moved, destination, arrow, 25))
            assertTrue(menu(moved, source).single().startsWith("Add item"))
            game.button(group, destination, op = 4, obj = arrow) // Remove the test stack.
            assertTrue(item(game.until(TICKS * 2), destination, 0xffff, 0))
        }
    }

    @Test
    fun `native Admin previews selections and shows expandable groups and item icons`() {
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires an isolated test developer")
        val group = 30022
        LiveGateway.client().js5(255, 255)
        loginReady(checkNotNull(developer)).use { game ->
            game.command("admin")
            assertTrue(game.until(TICKS).any { it is IfOpenSub && it.interfaceId == group })
            game.button(group, 24) // Cheats
            game.until(TICKS)
            game.command("tsps-native-window:$group:v:200:600:0")
            fun scripts(packets: List<*>) = packets.filterIsInstance<RunClientScript>()
            val collapsed = scripts(game.until(TICKS))
            val toggle = collapsed.filter { it.id == NativeList.TEXT }.map { it.values.filterIsInstance<String>() }
                .first { it[0] == "+" && it[1] == "Temporary modes" }
            game.command(toggle[2] + "1")
            val expanded = scripts(game.until(TICKS))
            val noclip = expanded.first { it.id == NativeList.TEXT && it.values.filterIsInstance<String>()[1] == "Noclip" }
            assertTrue((noclip.values[2] as Int) > 10, "nested actions are indented")
            game.command(noclip.values.filterIsInstance<String>()[2] + "1")
            assertTrue(scripts(game.until(TICKS)).any { it.id == NativeList.BACKGROUND && it.values[7] == 0x54432c },
                "the selected row receives the Admin highlight")
            game.button(group, 25) // Spawn
            game.until(TICKS)
            game.button(group, 531) // Items
            game.until(TICKS)
            game.command("tsps-native-window:$group:q:995:")
            val results = scripts(game.until(TICKS * 2))
            assertTrue(results.any { it.id == NativeList.ICON && it.values.last() == 995 }, "Coins have a native preview")
        }
    }

    @Test
    fun `staff spawners open native results and forward the selected quantity`() {
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires a test developer")
        val group = 30025
        LiveGateway.client().js5(255, 255)
        loginReady(checkNotNull(developer)).use { game ->
            game.command("clearinv")
            game.until(TICKS)
            game.command("items 995")
            val item = game.until(TICKS)
            assertTrue(item.any { it is IfOpenSub && it.interfaceId == group })
            val coins = item.filterIsInstance<RunClientScript>().last {
                it.id == 30014 && it.values.filterIsInstance<String>()[1] == "Coins"
            }.values.filterIsInstance<String>()
            assertEquals(listOf("Spawn 1", "Spawn 5", "Spawn 10", "Spawn X"), coins.takeLast(4))
            game.command(coins[2] + "2")
            val reward = game.until(TICKS)
            assertTrue(reward.any {
                when (it) {
                    is UpdateInvFull -> it.inventoryId == 93 && it.objs.any { obj -> obj.id == 995 && obj.count == 5 }
                    is UpdateInvPartial -> it.inventoryId == 93 && it.objs.any { obj -> obj.id == 995 && obj.count == 5 }
                    else -> false
                }
            }, "Spawn 5 adds coins, messages: ${reward.filterIsInstance<MessageGame>().map { it.message }}, callback: ${coins[2]}")
            game.closeModal()
            assertTrue(game.until(TICKS).any { it is IfCloseSub })
            game.command("npcs")
            assertTrue(game.until(TICKS).any { it is IfOpenSub && it.interfaceId == group })
            game.command("tsps-native-window:30025:q:goblin:")
            val creatures = game.until(TICKS).filterIsInstance<RunClientScript>()
            assertTrue(creatures.any { it.id == 30020 }, "NPC results bind a native model")
            assertTrue(creatures.any { it.id == 30014 && it.values.filterIsInstance<String>()[1] == "Goblin" })
        }
    }

    @Test
    fun `Bestiary restores its search and exact scroll position from Monster Examine`() {
        val base = "http://127.0.0.1:${TestCache.config.websocketPort}/api/interfaces"
        assumeTrue(listOf(30021, 30023).all { !TspsContent("$base/$it")().isNullOrBlank() },
            "requires Monster Examine and Bestiary")
        LiveGateway.client().js5(255, 255)
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires an onboarded play-test account")
        loginReady(checkNotNull(developer)).use { game ->
            game.command("bestiary")
            game.until(TICKS)
            game.command("tsps-native-window:30023:q:a:")
            game.until(TICKS)
            game.command("tsps-native-window:30023:v:442:220:177")
            val scrolled = game.until(TICKS).filterIsInstance<RunClientScript>()
            val examine = scrolled.filter { it.id == NativeList.TEXT }.map { it.values.filterIsInstance<String>() }
                .first { it[0] == "Examine" && it[2].isNotEmpty() }[2]
            game.command(examine + "1")
            val details = game.until(TICKS)
            assertTrue(details.any { it is IfOpenSub && it.interfaceId == 30021 })
            assertTrue(details.any { it is RunClientScript && it.id == NativeTooltip.BIND_STATUS })
            game.button(30021, 7)
            val returned = game.until(TICKS)
            assertTrue(returned.any { it is IfOpenSub && it.interfaceId == 30023 })
            assertTrue(returned.any { it is IfSetText && it.interfaceId == 30023 && it.text == "a" })
            val scripts = returned.filterIsInstance<RunClientScript>()
            val restore = scripts.indexOfFirst { it.id == NativeList.RESTORE_SCROLL && it.values.last() == 177 }
            val size = scripts.indexOfFirst { it.id == NativeInterface.SCROLL_SCRIPT && it.values.first() == ((30023 shl 16) or 7) }
            assertTrue(size >= 0 && restore > size, "restore the pixel offset after setting the scroll extent")

            game.command("bestiary goblin")
            val newQuery = game.until(TICKS)
            assertTrue(newQuery.any { it is IfSetText && it.interfaceId == 30023 && it.text == "goblin" })
            assertTrue(newQuery.any { it is RunClientScript && it.id == NativeList.RESET_SCROLL })
            assertTrue(newQuery.none { it is RunClientScript && it.id == NativeList.RESTORE_SCROLL })
        }
    }

    @Test
    fun `Monster Examine binds actual drop details to native hover listeners`() {
        val base = "http://127.0.0.1:${TestCache.config.websocketPort}/api/interfaces"
        assumeTrue(listOf(30021, 30023).all { !TspsContent("$base/$it")().isNullOrBlank() },
            "requires Monster Examine and Bestiary")
        LiveGateway.client().js5(255, 255)
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires an onboarded play-test account")
        loginReady(checkNotNull(developer)).use { game ->
            // NPC 3254 is the Guard exercised by the server's drop-description fixture.
            game.command("bestiary 3254")
            fun rows(packets: List<*>) = packets.filterIsInstance<RunClientScript>().filter { it.id == NativeList.TEXT }
                .map { it.values.filterIsInstance<String>() }
            var catalogue = rows(game.until(TICKS))
            catalogue.firstOrNull { it[0] == "See variants" }?.let {
                game.command(it[2] + "1")
                catalogue = rows(game.until(TICKS))
            }
            val examine = catalogue.first { it[0] == "Examine" && it[2].isNotEmpty() }[2]
            game.command(examine + "1")
            val details = game.until(TICKS)
            assertTrue(details.any { it is IfOpenSub && it.interfaceId == 30021 })
            val scripts = details.filterIsInstance<RunClientScript>()
            val tooltips = scripts.filter { it.id == NativeTooltip.BIND_ROW }
            assertTrue(tooltips.isNotEmpty(), "Guard drop cards should include their hover text before the first viewport report")
            assertTrue(tooltips.all { it.values.last().toString().isNotBlank() })
            val background = scripts.first { it.id == NativeList.BACKGROUND && it.values[7] == 0x28221b }
            assertTrue((background.values[4] as Int) >= 112, "drop cards should have their intended width at open")
        }
    }

    @Test
    fun `Bestiary frames expanded variants and collapses them again`() {
        val base = "http://127.0.0.1:${TestCache.config.websocketPort}/api/interfaces"
        assumeTrue(!TspsContent("$base/30023")().isNullOrBlank(), "requires the optional Bestiary plugin")
        LiveGateway.client().js5(255, 255)
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires an onboarded play-test account")
        loginReady(checkNotNull(developer)).use { game ->
            fun variantControl(packets: List<*>) = packets.filterIsInstance<RunClientScript>()
                .filter { it.id == NativeList.TEXT }
                .map { it.values.filterIsInstance<String>() }
                .first { it[0] == "See variants" }[2]
            fun groupOutlines(packets: List<*>) = packets.filterIsInstance<RunClientScript>()
                .count { it.id == NativeList.BACKGROUND && it.values[7] == 0xa88a52 && it.values[9] == 0 }
            game.command("bestiary goblin")
            val collapsed = game.until(TICKS)
            assertEquals(0, groupOutlines(collapsed))
            game.command(variantControl(collapsed) + "1")
            val expanded = game.until(TICKS)
            assertEquals(1, groupOutlines(expanded))
            game.command(variantControl(expanded) + "1")
            assertEquals(0, groupOutlines(game.until(TICKS)))
        }
    }

    @Test
    fun `Bestiary sends the spawn pins and the navigator changes which one is selected`() {
        val base = "http://127.0.0.1:${TestCache.config.websocketPort}/api/interfaces"
        assumeTrue(!TspsContent("$base/30023")().isNullOrBlank(), "requires the optional Bestiary plugin")
        LiveGateway.client().js5(255, 255)
        val developer = LiveGateway.developerName
        assumeTrue(developer != null, "requires an onboarded play-test account")
        loginReady(checkNotNull(developer)).use { game ->
            game.command("bestiary goblin")
            val catalogue = game.until(TICKS)
            assertTrue(catalogue.any { it is IfOpenSub && it.interfaceId == 30023 })
            val cardBackgrounds = catalogue.filterIsInstance<RunClientScript>().filter { it.id == NativeList.BACKGROUND }
            assertTrue(cardBackgrounds.any { it.values[7] == 0x806845 && it.values[9] == 0 },
                "the gold card border is outlined, so it doesn't cover the card or its hover colour")
            assertTrue(cardBackgrounds.any { it.values[7] == 0x28221b && it.values[9] == 1 && it.values[10] == 0x493d2b })
            val result = catalogue.filterIsInstance<RunClientScript>().filter { it.id == 30014 }
                .map { it.values.filterIsInstance<String>() }
                .last { it[1] == "Goblin" && it[2].isNotEmpty() }
            game.command(result[2] + "2")
            val map = game.until(TICKS)
            assertTrue(map.any { it is IfOpenSub && it.interfaceId == 595 })
            val scripts = map.filterIsInstance<RunClientScript>()
            assertTrue(scripts.count { it.id == BestiaryMapPins.CREATE } > 1)
            assertTrue(scripts.any { it.id == BestiaryMinimapPins.TRACK && it.values.last() != 0 },
                "Find starts the minimap overlay as well as the map overlay")
            val first = scripts.last { it.id == NativeInterface.MAP_FOCUS_SCRIPT }.values
            game.button(30024, 12)
            val next = game.until(TICKS).filterIsInstance<RunClientScript>()
            assertTrue(next.any { it.id == NativeInterface.MAP_FOCUS_SCRIPT && it.values != first })
            game.button(30024, 14)
            val cleared = game.until(TICKS).filterIsInstance<RunClientScript>()
            assertTrue(cleared.any { it.id == BestiaryMapPins.TRACK && it.values == listOf(0) })
            assertTrue(cleared.any { it.id == BestiaryMinimapPins.TRACK && it.values.last() == 0 })
        }
    }

    @Test
    fun `Trickster grants Sage greaves and native Wear keeps the custom item identity`() {
        val (league) = ServedCache.parse(TspsContent(TestCache.config.leagueContentUrl)().orEmpty())
        assumeTrue(league in listOf(4, 9), "requires the Trailblazer Reloaded relics")
        val greaves = 50002
        val client = LiveGateway.client()
        client.js5(255, 255)
        val config = ReferenceTable.decode(Container.decompress(client.js5(255, 2)))
        val itemFiles = GroupFiles.split(Container.decompress(client.js5(2, 10)), config.groups.getValue(10).files)
        val nativeGreaves = ObjTypes.decode(itemFiles.getValue(greaves))
        assertEquals(10, nativeGreaves.wearpos, "RuneLite's cache must supply the feet slot")
        assertEquals("Greaves that give you blazing speed.", nativeGreaves.examine)
        loginReady().use { game ->
            game.button(656, 44) // View Relics.
            assertTrue(game.until(TICKS).any { it is IfOpenSub && it.interfaceId == 655 })
            game.button(655, 22, sub = 2) // Trickster is the third starter relic.
            game.until(TICKS)
            game.button(655, 51)
            val reward = game.until(TICKS)
            val slots = reward.mapNotNull {
                when (it) {
                    is UpdateInvFull -> if (it.inventoryId == 93) it.objs.indexOfFirst { obj -> obj.id == greaves }.takeIf { slot -> slot >= 0 } else null
                    is UpdateInvPartial -> if (it.inventoryId == 93) it.objs.firstOrNull { obj -> obj.id == greaves }?.slot else null
                    else -> null
                }
            }
            assertTrue(slots.isNotEmpty(), "Trickster should add the greaves to the inventory")
            game.closeModal()
            game.until(TICKS)
            game.button(149, 0, op = 3, sub = slots.last(), obj = greaves)
            assertTrue(game.until(TICKS).filterIsInstance<UpdateInvFull>().any {
                it.inventoryId == 94 && it.objs.getOrNull(10)?.id == greaves
            }, "the native Wear action equips the custom item in the feet slot")
        }
    }

    @Test
    fun `native quest row identities open the matching journal instead of dense browser neighbours`() {
        login().use { game ->
            game.until(TICKS)
            for ((nativeSlot, title) in listOf(16 to "Pirate's Treasure", 55 to "Elemental Workshop I")) {
                game.button(399, 7, op = 2, sub = nativeSlot)
                val messages = game.until(TICKS)
                val titles = messages.filterIsInstance<net.rsprox.protocol.game.outgoing.model.interfaces.IfSetText>()
                    .filter { it.interfaceId == 119 || it.interfaceId == 782 }
                    .map { it.text }
                assertTrue(titles.any { title in it }, "native row $nativeSlot expected $title; got $titles")
            }
        }
    }

    @Test
    fun `native quest events and map wiki ops use stock packet semantics`() {
        val (league) = ServedCache.parse(TspsContent(TestCache.config.leagueContentUrl)().orEmpty())
        login().use { game ->
            val startup = game.until(TICKS)
            val definitions = VarTypes(TestCache.cache)
            fun bit(id: Int): Int {
                val type = requireNotNull(definitions.varbit(id))
                val value = startup.mapNotNull {
                    when (it) {
                        is VarpSmall -> if (it.id == type.varp) it.value else null
                        is VarpLarge -> if (it.id == type.varp) it.value else null
                        else -> null
                    }
                }.lastOrNull() ?: 0
                return (value ushr type.lsb) and type.mask
            }
            assertEquals(357, bit(1782), "native cache maximum QP (rev 243, as live sends)")
            assertEquals(192, bit(11877), "native main quest total (rev 243, as live sends)")
            // League starting areas can award quests before the first journal update.
            if (league == null) {
                assertEquals(0, bit(6347), "fresh native main completion count")
                assertEquals(0, bit(13987), "fresh native subquest completion count")
                assertEquals(0, bit(14162), "fresh native miniquest completion count")
            }
            val events = startup
                .filterIsInstance<net.rsprox.protocol.game.outgoing.model.interfaces.IfSetEventsV2>()
                .last { it.interfaceId == 399 && it.componentId == 7 }
            assertEquals(0, events.start)
            assertEquals(224, events.end, "rev 243 cache: 0..224")
            assertEquals(31, events.events2, "live OP1–5; dormant Pin OP6 stays disabled")
            game.button(399, 7, op = 5, sub = 201)
            val wiki = game.until(TICKS)
                .filterIsInstance<net.rsprox.protocol.game.outgoing.model.misc.player.RunClientScript>()
                .single { it.id == 3300 }
            assertEquals(listOf("Search", "", "", "", "Scrambled!/Quick guide"), wiki.values)
            game.button(399, 7, op = 3, sub = 16)
            val map = game.until(TICKS)
                .filterIsInstance<net.rsprox.protocol.game.outgoing.model.misc.player.RunClientScript>()
                .single { it.id == 3331 }
            assertEquals((595 shl 16) or 3, map.values[0])
            assertEquals(3, map.values.size)
        }
    }

    private fun login(): HeadlessClient.Game {
        val result = LiveGateway.client().login(LiveGateway.newAccount("gwui"), PASSWORD, modulus)
        assertEquals(OK, result.code)
        return result.game!!
    }

    private fun loginReady(name: String = LiveGateway.newAccount("gwui")): HeadlessClient.Game {
        val game = LiveGateway.login(name)
        try {
            // Complete the ordinary League onboarding so it doesn't replace our modal.
            var received = game.until(TICKS)
            repeat(5) {
                val groups = received.filterIsInstance<IfOpenSub>().map { it.interfaceId }
                when (groups.lastOrNull { it in setOf(378, 558, 679, 677) }) {
                    378 -> game.button(378, 72)
                    558 -> {
                        game.sendVarByte(GameClientProt.RESUME_P_STRINGDIALOG.opcode, name.toByteArray(Charsets.US_ASCII) + byteArrayOf(0))
                        game.until(TICKS)
                        game.button(558, 18)
                    }
                    679 -> game.button(679, 74)
                    677 -> game.button(677, 9)
                    else -> return game
                }
                received = game.until(TICKS)
            }
            error("Character setup did not finish")
        } catch (error: Throwable) {
            game.close()
            throw error
        }
    }

    /** Every packet up to and including the [ticks]th SERVER_TICK_END. */
    private fun HeadlessClient.Game.until(ticks: Int): List<Any> {
        val messages = ArrayList<Any>()
        var seen = 0
        while (seen < ticks) {
            val message = next() ?: error("stream ended")
            messages += message
            if (message is ServerTickEnd) seen++
        }
        return messages
    }

    private fun List<Any>.lastRunVarp(): Int? = filterIsInstance<VarpSmall>().lastOrNull { it.id == RUN_VARP }?.value

    private companion object {
        const val NAME_SET_VARBIT = 8119
        const val PASSWORD = "gateway-test"
        const val OK = 2
        const val TICKS = 4
        const val INVENTORY = 149
        const val EQUIPMENT = 387
        const val SKILLS = 320
        const val SKILL_COUNT = 23
        const val ORBS = 160
        const val RUN_ORB = 28
        const val RUN_VARP = 173
        const val LOGOUT_TAB = 182
        const val LOGOUT_BUTTON = 8
    }
}
