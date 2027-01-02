package gateway.down

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gateway.cache.NATIVE_WINDOW_PREFIX
import gateway.cache.CommandsWindow
import gateway.cache.CHAT_KEY_LISTENER
import gateway.cache.BestiaryMapPins
import gateway.cache.BestiaryMinimapPins
import gateway.cache.NativeList
import gateway.cache.NativeInterface
import gateway.cache.NativeTooltip
import gateway.cache.NpcIconZoom
import gateway.cache.flag
import gateway.cache.number
import gateway.cache.string
import gateway.tsps.TspsClientPacket
import net.rsprot.protocol.game.outgoing.interfaces.IfSetEventsV2
import net.rsprot.protocol.game.outgoing.interfaces.IfSetHide
import net.rsprot.protocol.game.outgoing.interfaces.IfSetObject
import net.rsprot.protocol.game.outgoing.interfaces.IfSetText
import net.rsprot.protocol.game.outgoing.misc.player.RunClientScript
import net.rsprot.protocol.game.outgoing.misc.player.MessageGame
import net.rsprot.protocol.message.OutgoingGameMessage
import java.util.Locale

/** Each native window's catalogue, tab and selection are scoped to one authenticated game session. */
internal class NativeWindows(
    private val send: (OutgoingGameMessage) -> Unit,
    private val upstream: (ByteArray) -> Unit,
    private val itemExamine: (Int) -> String?,
    private val npcIconZoom: NpcIconZoom? = null,
    private val widgetParent: (Int) -> Int? = { null },
    private val mountedAt: (Int) -> Int? = { null },
) {
    private data class Open(
        val layout: NativeInterface,
        val target: Int,
        var query: String = "",
        var tab: Int = 0,
        var tabs: List<List<Any>> = emptyList(),
        val parts: MutableMap<Int, List<JsonObject>> = linkedMapOf(),
        var selection: Int? = null,
        var searchSession: String = "",
        var sequence: Int = 0,
        var epoch: Int = 0,
        var visible: Map<Int, JsonObject> = emptyMap(),
        var viewportWidth: Int,
        var viewportHeight: Int,
        var scrollBucket: Int = 0,
        var scrollY: Int = 0,
        var restoreScroll: Int? = null,
        val virtual: Boolean = layout.list?.cards != null || layout.list?.declaration?.has("overscan") == true ||
            layout.search?.socket?.has("pageSize") == true,
        var remoteTotal: Int? = null,
        var searchError: Boolean = false,
        val pages: MutableMap<Int, List<JsonObject>> = linkedMapOf(),
        val pending: MutableSet<Int> = mutableSetOf(),
        val expanded: MutableMap<Int, Boolean> = mutableMapOf(),
        var dirty: Boolean = false,
        var reset: Boolean = true,
    ) {
        val group get() = layout.group.group
        val base get() = group shl 16
    }

    private val opened = mutableMapOf<Int, Open>()
    private val retained = mutableMapOf<Int, Open>()
    private var commandsTarget: Int? = null
    private data class MapSelection(val pins: List<Int>, val focus: Int, val expiresAt: Long)
    private var mapSelection: MapSelection? = null
    private var mapFocus: Int? = null
    private var mapDirty = false
    private var minimapLayer: BestiaryMinimapPins.Layer? = null
    private var minimapAllowed = false
    private var minimapDirty = false
    private val paintedMinimaps = mutableSetOf<BestiaryMinimapPins.Layer>()

    fun minimapRoot(layer: BestiaryMinimapPins.Layer?) {
        minimapLayer = layer
        minimapDirty = layer != null
    }

    fun open(layout: NativeInterface, target: Int) {
        close(target)
        val group = layout.group.group
        if (group == NativeInterface.BESTIARY_MAP) mapDirty = true
        val restored = retained.remove(group)?.takeIf { it.layout === layout }
        val state = restored?.copy(target = target, dirty = true, restoreScroll = restored.scrollY) ?: run {
            val (width, height) = layout.initialListViewport()
            Open(layout, target, viewportWidth = width, viewportHeight = height)
        }
        opened[group] = state
        layout.search?.let { send(RunClientScript(it.init, emptyList())) }
        val status = layout.status
        if (layout.tooltipComponent != null && status?.has("tooltipComponent") == true) {
            run(NativeTooltip.BIND_STATUS, state.base or status.number("component"),
                state.base or status.number("tooltipComponent"), state.base or layout.tooltipComponent)
        }
        if (restored != null) drawQuery(state)
        val list = layout.list
        val viewport = layout.viewportComponent
        if (list != null && viewport != null && state.virtual) {
            val scrollUnit = if (layout.preserveState) 1 else list.rowHeight
            run(NativeList.VIEWPORT_INIT, state.base or list.view, state.base or viewport, scrollUnit,
                "$NATIVE_WINDOW_PREFIX$group:v:")
        }
    }

    fun close(target: Int) {
        if (commandsTarget == target) closeGroup(CommandsWindow.GROUP)
        opened.values.filter { it.target == target }.map { it.group }.forEach(::closeGroup)
    }

    fun openCommands(target: Int) {
        commandsTarget = target
        run(CommandsWindow.INIT)
    }

    fun closeGroup(group: Int) {
        val state = opened.remove(group)
        val commandsClosed = group == CommandsWindow.GROUP && commandsTarget != null
        if (commandsClosed) commandsTarget = null
        if (commandsClosed || state?.layout?.search != null) run(CHAT_KEY_LISTENER, 1)
        if (group == NativeInterface.BESTIARY_MAP && state != null) clearMapPins()
        if (state?.layout?.preserveState == true) retained[group] = state
        opened.values.filter { it.target ushr 16 == group }.map { it.group }.forEach(::closeGroup)
    }

    fun move(source: Int, target: Int) {
        if (commandsTarget == source) commandsTarget = target
        val state = opened.values.firstOrNull { it.target == source } ?: return
        opened[state.group] = state.copy(target = target)
    }

    /** Hiding a search or its container ends typing; showing it again never claims focus. */
    fun hide(uid: Int) {
        commandsTarget?.let {
            if (isAncestor(uid, CommandsWindow.uid(CommandsWindow.INPUT)) ||
                isAncestor(uid, CommandsWindow.uid(CommandsWindow.SEARCH_BOX))) {
                run(CommandsWindow.FOCUS, 0)
            }
        }
        for (state in opened.values) {
            val search = state.layout.search ?: continue
            if (isAncestor(uid, state.base or search.input) || isAncestor(uid, state.base or search.background))
                run(search.focus, 0)
        }
    }

    fun isAncestor(ancestor: Int, child: Int): Boolean {
        var uid = child
        val visited = mutableSetOf<Int>()
        while (visited.add(uid)) {
            if (uid == ancestor) return true
            val group = uid ushr 16
            val state = opened[group]
            val parent = state?.layout?.widgets?.get(uid and 0xffff)?.number("parentUid", -1)
            uid = when {
                parent != null && parent != -1 -> (group shl 16) or (parent and 0xffff)
                state != null -> state.target
                group == CommandsWindow.GROUP && uid != CommandsWindow.uid(CommandsWindow.ROOT) -> CommandsWindow.uid(CommandsWindow.ROOT)
                group == CommandsWindow.GROUP -> commandsTarget ?: return false
                else -> widgetParent(uid) ?: mountedAt(group) ?: return false
            }
        }
        return false
    }

    /** True for packets that feed the client-owned behavior rather than paint a component. */
    fun text(group: Int, component: Int, text: String): Boolean {
        val state = opened[group] ?: return false
        val search = state.layout.search
        val socket = search?.socket
        when {
            search != null && component == search.input -> {
                val query = text.take(search.limit)
                if (state.query != query) resetListScroll(state)
                state.query = query
                drawQuery(state)
                state.dirty = true
            }
            search != null && component in search.data -> {
                parse(text)?.takeIf { it.isJsonArray }?.asJsonArray?.let { packet ->
                    state.parts[component] = packet.mapNotNull { it.takeIf { it.isJsonObject }?.asJsonObject }
                    state.dirty = true
                }
            }
            state.layout.tabs?.number("layoutComponent") == component -> {
                parse(text)?.takeIf { it.isJsonObject }?.asJsonObject?.let { layout ->
                    val previousTab = state.tab
                    layout.get("active")?.asInt?.let {
                        if (state.tab != it) {
                            state.tab = it
                            resetListScroll(state)
                            state.selection = null
                        }
                    }
                    state.tabs = layout.getAsJsonArray("tabs")?.map { tab ->
                        tab.asJsonArray.map { row -> if (row.isJsonObject) row.asJsonObject.string("header") else row.asInt }
                    }.orEmpty()
                    paintTabs(state)
                    layout.getAsJsonArray("visibility")?.forEach {
                        val entry = it.asJsonObject
                        if (entry.flag("hidden")) hide((group shl 16) or entry.number("component"))
                        send(IfSetHide(group, entry.number("component"), entry.flag("hidden")))
                    }
                    val focusTabs = search?.declaration?.getAsJsonArray("focusOnTabs")
                    if (search != null && (layout.flag("focusSearch") || (focusTabs != null && previousTab != state.tab))) {
                        run(search.focus, if (focusTabs == null || focusTabs.any { it.asInt == state.tab }) 1 else 0)
                    }
                    state.dirty = true
                }
            }
            socket?.number("sessionComponent") == component -> {
                if (state.searchSession != text) {
                    state.searchSession = text
                    state.sequence = 0
                    state.pages.clear()
                    state.pending.clear()
                    state.remoteTotal = null
                    state.searchError = false
                }
            }
            socket?.number("responseComponent") == component && state.layout.list != null -> {
                parse(text)?.takeIf { it.isJsonObject }?.asJsonObject?.let { response ->
                    if (response.string("session") == state.searchSession && response.number("sequence") == state.sequence &&
                        response.string("query") == state.query) {
                        val offset = response.number("offset")
                        state.pending.remove(offset)
                        state.pages[offset] = response.getAsJsonArray("rows")?.map { it.asJsonObject }.orEmpty()
                        state.remoteTotal = response.number("total", state.pages[offset].orEmpty().size)
                        state.searchError = response.flag("error")
                        state.dirty = true
                    }
                }
            }
            else -> return false
        }
        return true
    }

    fun button(uid: Int): Boolean {
        val state = opened[uid ushr 16] ?: return false
        val component = uid and 0xffff
        // Dynamic row buttons run their local listener, which supplies a stable row identity.
        if (state.layout.list?.view == component) return true
        state.layout.search?.let { search ->
            if (component != search.input && component != search.background) run(search.focus, 0)
        }
        for (region in state.layout.scroll) {
            if (component in region.resetOn) run(NativeList.RESET_SCROLL, state.base or region.view)
        }
        val tabs = state.layout.tabs ?: return false
        val index = tabs.getAsJsonArray("components").indexOfFirst { it.asInt == component }
        if (index < 0 || index == state.tab || tabs.flag("serverDriven")) return false
        state.tab = index
        if (tabs.flag("clearQuery")) {
            state.query = ""
            drawQuery(state)
        }
        resetListScroll(state)
        state.dirty = true
        paintTabs(state)
        return false
    }

    fun input(message: String): Boolean {
        if (!message.startsWith(NATIVE_WINDOW_PREFIX)) return false
        val parts = message.removePrefix(NATIVE_WINDOW_PREFIX).split(':', limit = 3)
        val state = opened[parts.firstOrNull()?.toIntOrNull()] ?: return true
        val data = parts.getOrNull(2) ?: return true
        when (parts.getOrNull(1)) {
            "q" -> if (data.endsWith(':')) query(state, data.dropLast(1))
            "r" -> click(state, data)
            "v" -> viewport(state, data)
        }
        return true
    }

    private fun query(state: Open, text: String) {
        val search = state.layout.search ?: return
        if (text.length > search.limit || text.any { it !in ' '..'~' }) return
        state.query = text
        resetListScroll(state)
        if (state.layout.list?.select?.flag("clearOnQuery") == true) clearSelection(state)
        state.dirty = true
        if (!socketActive(state)) return
        state.pages.clear()
        state.pending.clear()
        state.remoteTotal = null
        state.searchError = false
        state.sequence++
        request(state, 0)
    }

    private fun socketActive(state: Open): Boolean {
        val socket = state.layout.search?.socket ?: return false
        val tabs = socket.getAsJsonArray("tabs")
        return state.searchSession.isNotEmpty() && (tabs == null || tabs.any { it.asInt == state.tab })
    }

    private fun resetListScroll(state: Open) {
        state.scrollBucket = 0
        state.scrollY = 0
        state.restoreScroll = null
        state.reset = true
    }

    private fun request(state: Open, offset: Int) {
        val socket = state.layout.search?.socket ?: return
        if (state.pending.size >= socket.number("retainedPages", 3).coerceAtLeast(1)) return
        if (!state.pending.add(offset)) return
        val request = JsonObject().apply {
            addProperty("session", state.searchSession)
            addProperty("sequence", state.sequence)
            addProperty("query", state.query)
            if (socket.has("pageSize")) addProperty("offset", offset)
        }
        upstream(TspsClientPacket.widgetSearch(state.base or socket.number("requestComponent"), request.toString()))
    }

    fun bestiaryMap(message: String): Boolean {
        val packet = parse(message)?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        if (packet.string("channel") != "bestiary") return false
        val data = packet.getAsJsonObject("data") ?: return true
        if (data.string("type") == "clear") {
            mapSelection = null
            mapFocus = null
            mapDirty = true
            minimapDirty = true
        } else if (data.string("type") == "minimap") {
            updateMinimapAvailability(data.flag("enabled"))
        } else if (data.string("type") == "find") {
            val index = data.number("focusIndex", -1)
            val points = data.getAsJsonArray("points") ?: return true
            val pins = points.take(256).map { value ->
                val point = value.takeIf { it.isJsonObject }?.asJsonObject
                val x = point?.number("x", -1) ?: -1
                val y = point?.number("y", -1) ?: -1
                val plane = point?.number("plane", -1) ?: -1
                if (x in 0..16383 && y in 0..16383 && plane in 0..3) (plane shl 28) or (x shl 14) or y else -1
            }
            val focused = pins.getOrNull(index)?.takeIf { it >= 0 } ?: return true
            val expiresAt = data.get("expiresAt")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asLong ?: return true
            val next = MapSelection(pins.filter { it >= 0 }.distinct(), focused, expiresAt)
            minimapDirty = minimapDirty || mapSelection != next
            if (data.has("minimap")) updateMinimapAvailability(data.flag("minimap"))
            mapFocus = focused
            mapSelection = next
            mapDirty = true
        }
        return true
    }

    private fun updateMinimapAvailability(allowed: Boolean) {
        if (minimapAllowed == allowed) return
        minimapAllowed = allowed
        minimapDirty = true
    }

    private fun clearMapPins() {
        run(BestiaryMapPins.TRACK, 0)
        run(NativeList.CLEAR, BestiaryMapPins.UID)
    }

    private fun paintMapPins() {
        mapFocus?.let { run(NativeInterface.MAP_FOCUS_SCRIPT, it) }
        mapFocus = null
        if (!mapDirty) return
        mapDirty = false
        clearMapPins()
        val selection = mapSelection ?: return
        val inPaintOrder = selection.pins.filter { it != selection.focus } + selection.focus
        inPaintOrder.forEachIndexed { slot, point ->
            run(BestiaryMapPins.CREATE, slot, point, if (point == selection.focus) 1 else 0)
        }
        run(BestiaryMapPins.TRACK, inPaintOrder.size)
    }

    private fun viewport(state: Open, data: String) {
        val list = state.layout.list ?: return
        val (width, height, offset) = data.split(':').map { it.toIntOrNull() }.takeIf { it.size == 3 } ?: return
        if (width == null || height == null || offset == null || width !in 1..8192 || height !in 1..8192 || offset < 0) return
        val bucket = if (state.layout.preserveState) offset / list.rowHeight else offset
        if (bucket > 32767) return
        state.scrollY = if (state.layout.preserveState) offset else bucket * list.rowHeight
        if (width == state.viewportWidth && height == state.viewportHeight && bucket == state.scrollBucket) return
        state.viewportWidth = width
        state.viewportHeight = height
        state.scrollBucket = bucket
        state.dirty = true
        val total = state.remoteTotal ?: return
        val size = state.layout.search?.socket?.number("pageSize") ?: return
        if (size <= 0 || !socketActive(state) || total == 0) return
        val center = (bucket / size * size).coerceAtMost((total - 1) / size * size)
        state.pages.keys.removeAll { kotlin.math.abs(it - center) > size }
        for (page in listOf(center, center - size, center + size)) {
            if (page in 0 until total && page !in state.pages && page !in state.pending) request(state, page)
        }
    }

    private fun click(state: Open, data: String) {
        val list = state.layout.list ?: return
        val (epoch, rowId, op) = data.split(':').map { it.toIntOrNull() }.takeIf { it.size == 3 } ?: return
        if (epoch != state.epoch || rowId == null || rowId !in 0..65534 || op == null) return
        val row = state.visible[rowId] ?: return
        if (op !in 1..NativeList.ROW_OPERATIONS || actions(list, row, state).getOrNull(op - 1).isNullOrEmpty()) return
        state.layout.search?.let { run(it.focus, 0) }
        if (row.flag("expandable") && op == 1) {
            state.expanded[rowId] = !isExpanded(state, row)
            state.dirty = true
            return
        }
        val local = list.declaration.getAsJsonObject("actions")
        if (op == 2 && local?.has("info") == true) {
            val info = row.getAsJsonObject("panel")?.string(local.getAsJsonObject("info").string("field")).orEmpty()
            if (info.isNotEmpty()) send(MessageGame(0, info))
            return
        }
        if (op == 3 && local?.flag("examine") == true) {
            val id = row.number("examineId", row.number("icon", -1))
            if (id >= 0) itemExamine(id)?.let { send(MessageGame(0, it)) }
            return
        }
        if (op == list.select?.number("op", 1)) {
            if (state.selection != rowId && list.select?.has("backgroundColor") == true) state.dirty = true
            state.selection = rowId
            paintSelection(state, row)
        }
        if (list.select?.flag("local") != true) {
            upstream(TspsClientPacket.ifButtonX(state.base or list.label, rowId, row.number("icon", -1), op))
        }
    }

    fun flush() {
        if (mapSelection?.let { System.currentTimeMillis() >= it.expiresAt } == true) {
            mapSelection = null
            mapFocus = null
            mapDirty = true
            minimapDirty = true
        }
        if (minimapDirty) {
            minimapDirty = false
            minimapLayer?.let { layer ->
                val selection = mapSelection.takeIf { minimapAllowed }
                if (selection != null || layer in paintedMinimaps) {
                    BestiaryMinimapPins.commands(layer, selection?.pins.orEmpty(), selection?.focus) { script, args ->
                        send(RunClientScript(script, args))
                    }
                }
                if (selection == null) paintedMinimaps.remove(layer) else paintedMinimaps.add(layer)
            }
        }
        if (NativeInterface.BESTIARY_MAP in opened) {
            paintMapPins()
        }
        for (state in opened.values) {
            if (!state.dirty) continue
            state.dirty = false
            render(state)
        }
    }

    private fun render(state: Open) {
        val list = state.layout.list ?: return
        val view = state.base or list.view
        val pageSize = state.layout.search?.socket?.number("pageSize", 0) ?: 0
        val remote = pageSize > 0 && socketActive(state)
        val rows = if (remote) state.pages.toSortedMap().values.flatten() else rows(state)
        val total = if (remote) state.remoteTotal ?: 0 else rows.size
        val layout = if (remote) {
            val rowsByPage = state.pages.flatMap { (offset, page) -> page.mapIndexed { index, row ->
                Placement(row, 0, (offset + index) * list.rowHeight, state.viewportWidth, list.rowHeight, stripe = (offset + index) and 1)
            } }
            RowLayout(rowsByPage, total * list.rowHeight)
        } else place(state, list, rows)
        val top = state.scrollBucket * list.rowHeight
        val minimumOverscan = list.rowHeight * 2
        val overscan = list.declaration.number("overscan", minimumOverscan).coerceAtLeast(minimumOverscan)
        val visible = if (!state.virtual) layout.rows else layout.rows.filter {
            it.y + it.height > top - overscan && it.y < top + state.viewportHeight + overscan
        }
        state.epoch++
        state.visible = visible.map { it.row }.filterNot { it.flag("header") }.associateBy { it.number("id") }
        state.layout.tooltipComponent?.let { run(NativeTooltip.HIDE, state.base or it, NativeTooltip.ALL) }
        run(NativeList.CLEAR, view)
        var child = 0
        list.cards?.getAsJsonObject("groupBackdrops")?.let { style ->
            for (frame in layout.frames) {
                val height = frame.bottom - frame.y
                if (frame.bottom <= top - overscan || frame.y >= top + state.viewportHeight + overscan) continue
                for ((colors, component) in listOf("backgroundColors" to "backgroundStart", "borderColors" to "borderStart")) {
                    val template = list.widgets.getValue(style.number(component))
                    val palette = style.getAsJsonArray(colors)
                    val color = palette?.takeIf { it.size() > 0 }?.get(frame.depth % palette.size())?.asInt
                        ?: template.number("color")
                    run(NativeList.BACKGROUND, view, child++, frame.x, frame.y, state.viewportWidth - frame.x, height,
                        0, color, template.number("opacity"), if (template.flag("filled")) 1 else 0, -1)
                }
            }
        }
        for (placement in visible) child = paintRow(state, list, placement, child)
        if (state.reset) run(NativeList.RESET_SCROLL, view)
        state.reset = false
        val bar = if (list.bar < 0) -1 else state.base or list.bar
        run(NativeInterface.SCROLL_SCRIPT, view, bar, layout.height)
        state.restoreScroll?.let { run(NativeList.RESTORE_SCROLL, view, bar, it) }
        state.restoreScroll = null
        state.layout.status?.let { status ->
            val message = when {
                state.searchError -> status.string("error")
                remote && state.remoteTotal == null && state.pending.isNotEmpty() -> status.string("loading")
                remote && state.query.trim().length < (state.layout.search?.socket?.number("minimumLength") ?: 0) &&
                    !(state.layout.search?.socket?.flag("allowNumeric") == true && state.query.toIntOrNull() != null) ->
                    state.layout.search?.socket?.string("idle").orEmpty()
                total == 0 -> status.string("empty")
                else -> status.string("matches").replace("%total", total.toString()).replace("%shown", total.toString())
            }
            send(IfSetText(state.group, status.number("component"), message))
        }
        rows.firstOrNull { !it.flag("header") && it.number("id") == state.selection }
            ?.let { paintSelection(state, it, showButtons = false) }
    }

    private fun rows(state: Open): List<JsonObject> {
        val ordered = state.layout.search?.data.orEmpty().flatMap { state.parts[it].orEmpty() }
        val catalog = ordered.associateBy { it.number("id") }
        val searchTab = state.layout.tabs?.get("searchTab")?.asInt
        val tab = if (state.query.isNotBlank() && searchTab != null) searchTab else state.tab
        val source = state.tabs.getOrNull(tab)?.mapNotNull { row ->
            if (row is Int) catalog[row] else JsonObject().apply {
                addProperty("header", true)
                addProperty("name", row.toString())
            }
        } ?: ordered
        val term = state.query.trim().lowercase(Locale.ROOT)
        val search = state.layout.search?.declaration
        val list = state.layout.list ?: return emptyList()
        val byId = source.filterNot { it.flag("header") }.associateBy { it.number("id") }
        val parents = byId.mapValues { (_, row) ->
            generateSequence(byId[row.number("parentId", -1)]) { byId[it.number("parentId", -1)] }
                .take(12).toList()
        }
        val matched = mutableSetOf<Int>()
        var section = ""
        for (row in source) {
            if (row.flag("header")) {
                section = row.string("name")
                continue
            }
            if (row.flag("expandable")) continue
            val id = row.number("id")
            val chain = parents[id].orEmpty()
            val names = (listOf(row) + chain).joinToString(" ") {
                it.string("name") + " " + it.string("terms") +
                    if (search?.flag("matchSectionAndInfo") == true) " " + it.getAsJsonObject("panel")?.string("info").orEmpty() else ""
            }
            val exact = term.toIntOrNull().takeIf { search?.flag("exactNumericTerms") == true }
            val text = if (search?.flag("matchSectionAndInfo") == true) "$section $names" else names
            val matches = if (exact != null) row.number("npc", row.number("id")) == exact
                else text.lowercase(Locale.ROOT).contains(term)
            if (matches) {
                matched.add(id)
                matched.addAll(chain.map { it.number("id") })
            }
        }
        var header: JsonObject? = null
        return buildList {
            for (row in source) {
                if (row.flag("header")) {
                    header = row
                    continue
                }
                if (row.flag("searchOnly") && term.isEmpty()) continue
                val id = row.number("id")
                if (id !in matched) continue
                val reveal = term.isNotEmpty() && list.declaration.get("searchExpandsGroups")?.asBoolean != false
                if (!reveal && parents[id].orEmpty().any { !isExpanded(state, it) }) continue
                header?.let(::add)
                header = null
                add(row)
            }
        }
    }

    private data class Placement(val row: JsonObject, val x: Int, val y: Int, val width: Int, val height: Int,
                                 val card: Boolean = false, val stripe: Int = 0)

    private data class GroupFrame(val id: Int, val depth: Int, val x: Int, val y: Int, var bottom: Int = y)
    private data class RowLayout(val rows: List<Placement>, val height: Int, val frames: List<GroupFrame> = emptyList())

    private fun place(state: Open, list: NativeList, rows: List<JsonObject>): RowLayout {
        val cards = list.cards
        val gap = cards?.number("gap") ?: 0
        val width = state.viewportWidth.coerceAtLeast(1)
        val height = cards?.number("height", list.rowHeight) ?: list.rowHeight
        val backdrop = cards?.getAsJsonObject("groupBackdrops")
        val padding = backdrop?.number("padding", 4)?.coerceIn(0, 16) ?: 0
        val chrome = list.declaration.getAsJsonObject("rowChrome")
        val expanded = if (backdrop == null) emptySet() else rows.map { it.number("parentId", -1) }.toSet()
        val frames = mutableListOf<GroupFrame>()
        val open = mutableListOf<GroupFrame>()
        val depths = mutableMapOf<Int, Int>()
        var top = 0
        var column = 0
        var priorParent = -1
        fun flush() {
            if (column == 0) return
            top += height + gap
            column = 0
        }
        fun closeFrames(parent: Int) {
            while (open.isNotEmpty() && open.last().id != parent) {
                flush()
                top += padding
                open.removeAt(open.lastIndex).bottom = top - gap
            }
        }
        val placements = buildList {
            for ((index, row) in rows.withIndex()) {
                val header = row.flag("header")
                val group = row.flag("expandable") && cards?.flag("groups") != true
                val parent = row.number("parentId", -1)
                val depth = depths[parent]?.plus(1) ?: 0
                if (row.flag("expandable")) depths[row.number("id")] = depth
                val opensFrame = row.flag("expandable") && row.number("id") in expanded
                closeFrames(parent)
                if (header || group || parent != priorParent || opensFrame) flush()
                if (opensFrame) top += padding
                val inset = if (open.isNotEmpty() || opensFrame) padding else 0
                val indent = (depth * (chrome?.number("indent") ?: 0))
                    .coerceAtMost(chrome?.number("maxIndent") ?: 0)
                val x = (indent + inset).coerceAtMost(width - 1)
                val available = (width - x - inset).coerceAtLeast(1)
                val frame = if (opensFrame) GroupFrame(row.number("id"), open.size, (x - inset).coerceAtLeast(0), top - padding) else null
                if (frame != null) frames.add(frame)
                if (header || group) {
                    val bandHeight = if (header) list.declaration.getAsJsonObject("headerStyle")?.number("height", list.rowHeight)
                        ?: list.rowHeight else list.declaration.number("groupHeight", list.rowHeight)
                    add(Placement(row, x, top, available, bandHeight, stripe = index and 1))
                    top += bandHeight + gap
                } else {
                    val columns = cards?.let {
                        ((available + gap) / (it.number("minWidth").coerceAtLeast(1) + gap)).coerceIn(1, it.number("maxColumns", 1))
                    } ?: list.columns.coerceAtLeast(1)
                    val cellWidth = ((available - (columns - 1) * gap) / columns).coerceAtLeast(1)
                    add(Placement(row, x + column * (cellWidth + gap), top, cellWidth, height, cards != null, index and 1))
                    if (++column == columns || opensFrame) flush()
                }
                if (frame != null) open.add(frame)
                priorParent = parent
            }
        }
        flush()
        closeFrames(-1)
        return RowLayout(placements, (top - gap).coerceAtLeast(0), frames)
    }

    private fun isExpanded(state: Open, row: JsonObject) = state.expanded[row.number("id")] ?: !row.flag("collapsed")

    private fun actions(list: NativeList, row: JsonObject, state: Open): List<String> {
        if (row.flag("header")) return emptyList()
        val groupAction = if (!row.flag("expandable")) "" else {
            list.declaration.getAsJsonArray("groupActions")?.let { return it.map { action -> action.asString } }
            if (isExpanded(state, row)) "Collapse" else "Expand"
        }
        if (groupAction.isNotEmpty() && !list.declaration.has("actions")) return listOf(groupAction)
        if (groupAction.isEmpty()) list.declaration.getAsJsonArray("leafActions")?.let { return it.map { action -> action.asString } }
        list.declaration.getAsJsonObject("actions")?.let {
            val info = it.getAsJsonObject("info")
            val hasInfo = !row.getAsJsonObject("panel")?.string(info?.string("field").orEmpty()).isNullOrEmpty()
            val hasItem = row.number("examineId", row.number("icon", -1)) >= 0
            return listOf(groupAction, if (hasInfo) info?.string("label").orEmpty() else "",
                if (it.flag("examine") && hasItem) "Examine" else "")
        }
        return list.actions
    }

    private fun paintRow(state: Open, list: NativeList, p: Placement, start: Int): Int {
        val row = p.row
        val header = row.flag("header")
        val group = row.flag("expandable")
        val view = state.base or list.view
        val style = if (header) list.declaration.getAsJsonObject("headerStyle") else null
        val background = list.widgets.getValue(list.background)
        val chrome = list.declaration.getAsJsonObject("rowChrome")
        val toggleGlyph = chrome?.number("toggleGlyphStart")
        val panel = row.getAsJsonObject("panel")
        val id = row.number("id")
        val options = actions(list, row, state)
        val optionPrefix = "$NATIVE_WINDOW_PREFIX${state.group}:r:${state.epoch}:$id:"
        var child = start

        fun box(x: Int, y: Int, width: Int, height: Int, color: Int, opacity: Int = 0, filled: Boolean = true, hover: Int = -1) {
            if (width <= 0 || height <= 0) return
            run(NativeList.BACKGROUND, view, child++, p.x + x, p.y + y, width, height, 0, color, opacity, if (filled) 1 else 0, hover)
        }

        fun text(component: Int, value: String, x: Int, y: Int, width: Int, height: Int,
                 optionsForPart: List<String> = emptyList(), part: JsonObject? = null) {
            if (width <= 0 || height <= 0) return
            val widget = list.widgets.getValue(component)
            val ops = List(NativeList.ROW_OPERATIONS) { optionsForPart.getOrElse(it) { "" } }
            run(NativeList.TEXT, view, child, p.x + x, p.y + y, width, height, 0,
                part?.number("fontId", widget.number("fontId")) ?: widget.number("fontId"),
                part?.number("textColor", widget.number("textColor")) ?: widget.number("textColor"),
                widget.number("yTextAlignment"), if (widget.flag("textShadowed")) 1 else 0,
                part?.number("textAlignment", widget.number("xTextAlignment")) ?: widget.number("xTextAlignment"),
                widget.number("lineHeight"), value, clean(row.string("name")),
                if (optionsForPart.isEmpty()) "" else optionPrefix, ops[0], ops[1], ops[2], ops[3])
            val events = ops.indices.filter { ops[it].isNotEmpty() }.fold(0) { bits, index -> bits or (1 shl index) }
            if (events != 0) send(IfSetEventsV2(state.group, list.view, child, child, 0, events))
            child++
        }

        fun icon(component: Int, x: Int, y: Int, width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            val npc = row.number("npc", -1)
            val item = row.number("icon", -1)
            if (npc >= 0) {
                val widget = list.widgets.getValue(component)
                val fullBody = row.flag("npcFullBody") || widget.flag("npcFullBody")
                val pitch = widget.number("rotationX")
                val yaw = widget.number("rotationY")
                val zoom = widget.number("modelZoom", 500)
                val camera = if (fullBody && list.cards != null) {
                    npcIconZoom?.preview(npc, width, height, pitch, yaw, zoom) ?: NpcIconZoom.Camera(zoom)
                } else {
                    NpcIconZoom.Camera(npcIconZoom?.fit(npc, fullBody, width, height, zoom) ?: zoom)
                }
                run(NativeList.NPC, view, child++, p.x + x, p.y + y, width, height, 0, npc,
                    row.number("animation", -1), pitch, yaw, camera.zoom, if (fullBody) 1 else 0,
                    camera.offsetX, camera.offsetY, if (camera.orthographic) 1 else 0)
            } else if (item >= 0 && (list.icon != list.label || !list.declaration.flag("textOnly"))) {
                run(NativeList.ICON, view, child++, p.x + x, p.y + y, width, height, 0, item)
            }
        }

        val markup = when {
            header -> list.declaration.string("headerLabel")
            group -> list.declaration.string("groupLabel")
            else -> list.declaration.string("itemLabel")
        }.ifEmpty { "%name" }
        val caption = markup.replace("%name", clean(row.string("name")))
            .replace("%detail", clean(row.string("detail"))).replace("%id", id.toString())
        val defaultColor = background.number("color")
        val colors = list.declaration.getAsJsonArray("stripeColors")
        val color = when {
            header -> style?.number("backgroundColor", defaultColor) ?: defaultColor
            group -> list.declaration.number("groupColor", defaultColor)
            state.selection == id -> list.select?.number("backgroundColor", defaultColor) ?: defaultColor
            else -> colors?.elementAtOrNull(p.stripe)?.asInt ?: defaultColor
        }
        if (background.number("type") == 3 || color != 0) {
            val tooltip = panel?.string(list.declaration.string("tooltipField")).orEmpty()
            val hover = if (options.any { it.isNotEmpty() } || tooltip.isNotEmpty()) background.number("mouseOverColor", -1) else -1
            val backgroundChild = child
            box(background.number("rawX"), 0, p.width, if (p.card || header || group) p.height
                else background.number("rawHeight", p.height), color, background.number("opacity"), hover = hover)
            val plate = state.layout.tooltipComponent
            if (tooltip.isNotEmpty() && plate != null && child > backgroundChild) {
                run(NativeTooltip.BIND_ROW, view, backgroundChild, state.base or plate, color, hover, tooltip)
            }
        }
        if (p.card && list.parts.isNotEmpty()) {
            val parts = if (group) list.parts + list.groupParts else list.parts
            for (part in parts) {
                val component = part.number("start")
                val widget = list.widgets.getValue(component)
                val control = list.controls.firstOrNull { it.number("start") == component }
                if (control?.flag("groupOnly") == true && !group || control?.flag("leafOnly") == true && group) continue
                val width = if (part.flag("stretch")) p.width - part.number("width") else part.number("width")
                val x = when (part.string("align")) {
                    "center" -> (p.width - width) / 2
                    "right" -> p.width - width + part.number("x")
                    else -> part.number("x")
                }
                val y = part.number("y")
                val height = part.number("height")
                val field = list.textColumns.firstOrNull { it.number("start") == component }?.string("field")
                val value = when {
                    component == list.label -> caption
                    component == toggleGlyph -> if (isExpanded(state, row)) "-" else "+"
                    field != null -> panel?.string(field).orEmpty()
                    control != null && group -> control.string("groupLabel").ifEmpty { widget.string("text") }
                    control != null -> control.string("label").ifEmpty { widget.string("text") }
                    else -> widget.string("text")
                }
                when {
                    component == list.icon -> icon(component, x, y, width, height)
                    widget.number("type") == 3 -> box(x, y, width, height, widget.number("color"), widget.number("opacity"),
                        widget.flag("filled"), widget.number("mouseOverColor", -1))
                    widget.number("type") == 4 -> {
                        val op = if (control == null) 0 else if (value.contains("Find")) 2 else 1
                        val attached = if (op == 0) options else options.mapIndexed { index, action -> if (index + 1 == op) action else "" }
                        text(component, value, x, y, width, height, attached, part)
                    }
                }
            }
        } else {
            val label = list.widgets.getValue(list.label)
            val icon = list.widgets.getValue(list.icon)
            if (!header && (!group || chrome == null) && list.icon != list.label) icon(list.icon, icon.number("rawX"),
                list.declaration.number("iconBaseY"), icon.number("rawWidth"), icon.number("rawHeight"))
            if (chrome != null) {
                fun decoration(field: String, x: Int, y: Int, width: Int, height: Int) {
                    val widget = list.widgets[chrome.number(field)] ?: return
                    box(x, y, width, height, widget.number("color"), widget.number("opacity"), widget.flag("filled"), widget.number("mouseOverColor", -1))
                }
                decoration("dividerStart", 0, p.height - 1, p.width, 1)
                if (header || p.x > 0) decoration("guideStart", if (header) 1 else -3,
                    if (header) 7 else 0, if (header) 3 else 1, if (header) p.height - 14 else p.height)
                if (group && toggleGlyph != null) {
                    decoration("borderStart", 1, 2, p.width - 2, p.height - 4)
                    val y = (p.height - 22) / 2
                    decoration("toggleStart", 7, y, 22, 22)
                    val expanded = isExpanded(state, row) || (state.query.isNotBlank() && list.declaration.get("searchExpandsGroups")?.asBoolean != false)
                    text(toggleGlyph, if (expanded) "-" else "+", 7, y, 22, 22, options)
                }
            }
            val labelX = style?.number("labelX", label.number("rawX"))
                ?: when {
                    group && chrome != null -> label.number("rawX").coerceAtLeast(34)
                    row.number("icon", -1) < 0 && row.number("npc", -1) < 0 -> list.declaration.number("labelXWithoutIcon", label.number("rawX"))
                    else -> label.number("rawX")
                }
            text(list.label, caption, labelX, style?.number("labelY") ?: list.declaration.number("labelBaseY"),
                p.width - labelX, style?.number("labelHeight", p.height) ?: p.height.coerceAtMost(label.number("rawHeight", p.height)),
                options, style)
            for (column in list.textColumns) {
                val component = column.number("start")
                val widget = list.widgets.getValue(component)
                text(component, panel?.string(column.string("field")).orEmpty(), widget.number("rawX"),
                    column.number("baseY"), widget.number("rawWidth"), widget.number("rawHeight"))
            }
        }
        return child
    }

    private fun paintTabs(state: Open) {
        val tabs = state.layout.tabs ?: return
        val labels = tabs.getAsJsonArray("labels")
        val active = tabs.getAsJsonObject("activeLabelIndices")?.number(state.tab.toString(), state.tab) ?: state.tab
        tabs.getAsJsonArray("geometry")?.forEach {
            val entry = it.asJsonObject
            val id = entry.number("component")
            val widget = state.layout.widgets[id] ?: return@forEach
            val base = entry.getAsJsonObject("base")
            val overrides = entry.getAsJsonObject("overrides")?.getAsJsonObject(state.tab.toString())
            fun field(name: String) = overrides?.get(name)?.asInt ?: base?.get(name)?.asInt ?: widget.number(name)
            run(NativeInterface.GEOMETRY_SCRIPT, state.base or id, field("rawX"), field("rawY"),
                field("xPositionMode"), field("yPositionMode"), field("rawWidth"), field("rawHeight"),
                field("widthMode"), field("heightMode"))
        }
        tabs.getAsJsonArray("labelComponents").forEachIndexed { index, component ->
            if (index >= labels.size()) return@forEachIndexed
            val template = tabs.string(if (index == active) "activeTemplate" else "inactiveTemplate").ifEmpty { "%s" }
            send(IfSetText(state.group, component.asInt, template.replace("%s", clean(labels[index].asString))))
            val plate = tabs.getAsJsonArray("components")?.get(index)?.asInt ?: return@forEachIndexed
            tabs.get(if (index == active) "activeColor" else "inactiveColor")?.asInt?.let {
                run(NativeInterface.COLOUR_SCRIPT, state.base or plate, it)
            }
        }
        tabs.getAsJsonArray("visibility")?.forEach {
            val entry = it.asJsonObject
            send(IfSetHide(state.group, entry.number("component"), entry.getAsJsonArray("tabs").none { tab -> tab.asInt == state.tab }))
        }
    }

    private fun paintSelection(state: Open, row: JsonObject, showButtons: Boolean = true) {
        val select = state.layout.list?.select ?: return
        val panel = row.getAsJsonObject("panel")
        select.get("emptyComponent")?.asInt?.let { send(IfSetHide(state.group, it, true)) }
        select.getAsJsonObject("texts")?.entrySet()?.forEach { (field, component) ->
            send(IfSetText(state.group, component.asInt, panel?.string(field).orEmpty()))
        }
        select.get("iconComponent")?.asInt?.let {
            val icon = row.number("icon", -1)
            val npc = row.number("npc", -1)
            if (npc >= 0) send(net.rsprot.protocol.game.outgoing.interfaces.IfSetNpcHead(state.group, it, npc))
            else send(IfSetObject(state.group, it, icon, if (icon < 0) 0 else 1))
            if (select.flag("autoHideIcon")) send(IfSetHide(state.group, it, npc < 0 && icon < 0))
        }
        if (showButtons) {
            select.getAsJsonArray("showComponents")?.forEach { send(IfSetHide(state.group, it.asInt, false)) }
            select.getAsJsonArray("actionComponents")?.forEach {
                val action = it.asJsonObject
                val hidden = panel?.string(action.string("field")).isNullOrEmpty()
                action.getAsJsonArray("components").forEach { component ->
                    send(IfSetHide(state.group, component.asInt, hidden))
                }
            }
        }
    }

    private fun clearSelection(state: Open) {
        state.selection = null
        val select = state.layout.list?.select ?: return
        select.get("emptyComponent")?.asInt?.let { send(IfSetHide(state.group, it, false)) }
        select.getAsJsonObject("texts")?.entrySet()?.forEach { (_, component) ->
            send(IfSetText(state.group, component.asInt, ""))
        }
        select.getAsJsonArray("clearComponents")?.forEach { send(IfSetHide(state.group, it.asInt, true)) }
    }

    private fun drawQuery(state: Open) {
        val search = state.layout.search ?: return
        send(IfSetText(state.group, search.query, state.query))
        run(search.display)
    }

    private fun run(id: Int, vararg args: Any) = send(RunClientScript(id, args.toList()))
    private fun clean(text: String) = text.replace("<", "").replace(">", "")
    private fun parse(text: String) = runCatching { JsonParser.parseString(text) }.getOrNull()
}
