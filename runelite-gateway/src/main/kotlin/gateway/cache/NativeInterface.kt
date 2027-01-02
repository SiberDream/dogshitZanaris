package gateway.cache

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import gateway.cache.Op.*

/** Cache components plus the native behavior declared for a TSPS window. */
class NativeInterface private constructor(
    val group: NewGroup,
    val components: Set<Int>,
    val buttons: Map<Int, Int>,
    val scroll: List<ScrollRegion>,
    val targets: Set<Int>,
    internal val search: NativeSearch?,
    internal val list: NativeList?,
    internal val tabs: JsonObject?,
    internal val status: JsonObject?,
    internal val widgets: Map<Int, JsonObject>,
    internal val viewportComponent: Int?,
    internal val tooltipComponent: Int?,
    internal val preserveState: Boolean,
    val blocksGameplay: Boolean,
) {
    internal fun scripts() = search?.scripts().orEmpty()

    /** Initial viewport in the 512×334 modal. Resize events supply live dimensions afterwards. */
    internal fun initialListViewport(): Pair<Int, Int> {
        if (list == null) return 0 to 0
        fun dimension(component: Int, axis: String, modalSize: Int): Int {
            val widget = widgets.getValue(component)
            val declared = widget.number(axis.lowercase())
            if (declared > 0) return declared
            val raw = widget.number("raw$axis")
            val mode = widget.number("${axis.lowercase()}Mode")
            if (mode !in 1..2) return raw.coerceAtLeast(1)
            val parent = widget.number("parentUid", -1)
            val parentSize = if (parent == -1) modalSize else dimension(parent and 0xffff, axis, modalSize)
            return (if (mode == 1) parentSize - raw else (parentSize * raw) shr 14).coerceAtLeast(1)
        }
        return dimension(list.view, "Width", 512) to dimension(list.view, "Height", 334)
    }

    data class ScrollRegion(val view: Int, val bar: Int, val height: Int, val heightComponent: Int?, val resetOn: Set<Int>)

    companion object {
        const val SCROLL_SCRIPT = 30010
        const val OPBASE_SCRIPT = 30011
        const val GEOMETRY_SCRIPT = 30021
        const val COLOUR_SCRIPT = 30022
        const val MAP_FOCUS_SCRIPT = 30023
        const val NPC_BODY_SCRIPT = 30024
        const val ACTIONS_SCRIPT = 30048
        const val POSITION_SCRIPT = 30049
        const val NPC_PREVIEW_SCRIPT = 30050
        const val ACTION_SLOTS = 10
        internal const val HOVER_SCRIPT = 30037
        private const val UNHOVER_SCRIPT = 30038
        const val BESTIARY_MAP = 30024
        private const val BUILD_SCROLLBAR = 30
        private const val UPDATE_SCROLLBAR = 72
        val SUPPORTED = setOf(
            30003, 30007, 30008, 30009, 30011, 30015, 30020, // Presets, Teleports, Max hits, shops, duel, summary, grouping
            30021, 30022, 30023, BESTIARY_MAP, 30025, 30026, 30127, 30224, // Examine, admin, Bestiary, navigator, staff tools, bots, pumpkin map
            30027, // League X relic teleports
        )

        fun read(group: Int, body: String): NativeInterface? {
            if (body.isBlank()) return null
            val definition = JsonParser.parseString(body).asJsonObject
            require(definition.number("groupId") == group && group in SUPPORTED)
            val nativeGeometry = definition.getAsJsonObject("nativeGeometry")
            val widgets = definition.getAsJsonArray("widgets").associate { entry ->
                val widget = entry.asJsonObject
                val id = widget.number("fileId")
                val geometry = nativeGeometry?.getAsJsonObject(id.toString())
                id to (geometry?.let { override ->
                    widget.deepCopy().apply {
                        for (field in GEOMETRY_FIELDS) override.get(field)?.let { add(field, it) }
                    }
                } ?: widget)
            }
            val list = definition.getAsJsonObject("list")?.let { NativeList(group, it, widgets) }
            val query = widgets.keys.max() + 1
            val viewport = if (list == null) null else query + 2
            val status = definition.getAsJsonObject("status")
            val tooltip = (query + 3).takeIf { list?.declaration?.has("tooltipField") == true || status?.has("tooltipComponent") == true }
            val search = definition.getAsJsonObject("search")?.let {
                val background = it.number("backgroundComponent")
                val scrollClicks = definition.getAsJsonArray("scroll").orEmptyObjects()
                    .flatMap { region -> listOf(region.number("viewComponent"), region.number("scrollbarComponent", -1)) }
                val blurOnClick = (listOfNotNull(list?.view, list?.bar, status?.number("component")) + scrollClicks).distinct()
                    .filter { id -> id != background && id != it.number("inputComponent") && widgets[id]?.has("onClick") == false }
                val visibility = mutableListOf<Int>()
                var component = it.number("inputComponent")
                while (component !in visibility && component in widgets) {
                    visibility += component
                    val parent = widgets.getValue(component).number("parentUid", -1)
                    if (parent == -1) break
                    component = parent and 0xffff
                }
                NativeSearch(group, it, query, query + 1, widgets.getValue(background).number("color"), blurOnClick, visibility)
            }
            val files = widgets.mapValues { (id, widget) ->
                val pooled = id in list?.pools.orEmpty()
                val encoded = if (pooled) widget.deepCopy().apply { add("isHidden", JsonPrimitive(true)) } else widget
                val hover = !pooled && id != search?.background && id != search?.input &&
                    widget.number("type") in setOf(3, 4) && widget.has("mouseOverColor") &&
                    !widget.has("onMouseOver") && !widget.has("onMouseLeave")
                NativeWidgetCodec.encode(encoded, allowActions = !pooled, hoverListener = if (hover)
                    listOf(HOVER_SCRIPT, (group shl 16) or id, widget.number("mouseOverColor")) else emptyList())
            }.toMutableMap()
            if (search != null) {
                val storage = widgets.getValue(search.input).deepCopy().apply {
                    addProperty("text", "")
                    addProperty("isHidden", true)
                }
                files[query] = NativeWidgetCodec.encode(storage, allowActions = false)
                files[search.focusState] = files.getValue(query)
                if (viewport != null) files[viewport] = files.getValue(query)
            }
            if (tooltip != null) files.putAll(NativeTooltip.widgets(tooltip))
            val buttons = widgets.filterKeys { it !in list?.pools.orEmpty() && it != search?.background && it != search?.input }
                .mapValues { it.value.number("flags") }.filterValues { it != 0 }
            val scroll = definition.getAsJsonArray("scroll").orEmptyObjects().map { region ->
                val view = region.number("viewComponent")
                val bar = region.number("scrollbarComponent", -1)
                require(view in widgets && (bar == -1 || bar in widgets)) { "invalid scroll region in $group" }
                ScrollRegion(view, bar, region.number("contentHeight"), region.get("contentHeightComponent")?.asInt,
                    region.getAsJsonArray("resetOnComponents")?.map { it.asInt }?.toSet().orEmpty())
            }
            val targets = definition.getAsJsonArray("targetComponents")?.map { it.asInt }?.toSet().orEmpty()
            return NativeInterface(NewGroup(3, group, "tsps_interface_$group", NativeWidgetCodec.fillGaps(files)),
                files.keys.toSet(), buttons, scroll, targets,
                search, list, definition.getAsJsonObject("tabs"), status, widgets, viewport, tooltip,
                definition.flag("preserveState"), definition.getAsJsonObject("lifecycle")?.get("blocksGameplay")?.asBoolean != false)
        }

        private val GEOMETRY_FIELDS = listOf("rawX", "rawY", "rawWidth", "rawHeight", "modelZoom",
            "width", "height", "widthMode", "heightMode", "xPositionMode", "yPositionMode", "scrollWidth", "scrollHeight", "lineHeight")

        internal fun actionsScript(): NewGroup = NewGroup(12, ACTIONS_SCRIPT, "tsps_widget_actions",
            script(ints = 1, intArgs = 1, strings = ACTION_SLOTS, stringArgs = ACTION_SLOTS) {
                op(ILOAD, 0); op(IF_CLEAROPS)
                for (slot in 0 until ACTION_SLOTS) {
                    op(OLOAD, slot); op(STRING_LENGTH); push(0); branch(IF_ICMPEQ, "next$slot")
                    push(slot + 1); op(OLOAD, slot); op(ILOAD, 0); op(IF_SETOP)
                    label("next$slot")
                }
            })

        fun scripts(): List<NewGroup> = listOf(
            NewGroup(12, SCROLL_SCRIPT, "tsps_scroll_region", script(ints = 3, intArgs = 3) {
                val view = 0
                val bar = 1
                val contentHeight = 2
                push(0); op(ILOAD, contentHeight); op(ILOAD, view); op(IF_GETHEIGHT); op(MAX)
                op(ILOAD, view); op(IF_SETSCROLLSIZE)
                push(SCROLL_SCRIPT); op(ILOAD, view); op(ILOAD, bar); op(ILOAD, contentHeight)
                push("iii"); op(ILOAD, view); op(IF_SETONRESIZE)
                op(ILOAD, bar); push(-1); branch(IF_ICMPEQ, "done")
                op(ILOAD, bar); op(IF_GETHEIGHT); push(32); branch(IF_ICMPLE, "hide")
                push(0); op(ILOAD, bar); op(IF_SETHIDE)
                op(ILOAD, bar); push(1); op(CC_FIND); push(1); branch(IF_ICMPEQ, "update")
                op(ILOAD, bar); op(ILOAD, view); op(INVOKE, BUILD_SCROLLBAR)
                label("update")
                op(ILOAD, bar); op(ILOAD, view); op(ILOAD, view); op(IF_GETSCROLLY); op(INVOKE, UPDATE_SCROLLBAR)
                op(RETURN)
                label("hide"); push(1); op(ILOAD, bar); op(IF_SETHIDE)
                op(ILOAD, bar); op(CC_DELETEALL)
                push(-1); push(""); op(ILOAD, view); op(IF_SETONSCROLLWHEEL)
                label("done")
            }),
            NewGroup(12, OPBASE_SCRIPT, "tsps_opbase", script(ints = 1, intArgs = 1, strings = 1, stringArgs = 1) {
                op(OLOAD, 0); op(ILOAD, 0); op(IF_SETOPBASE)
            }),
            NewGroup(12, GEOMETRY_SCRIPT, "tsps_widget_geometry", script(ints = 9, intArgs = 9) {
                for (index in 1..4) op(ILOAD, index)
                op(ILOAD, 0); op(IF_SETPOSITION)
                for (index in 5..8) op(ILOAD, index)
                op(ILOAD, 0); op(IF_SETSIZE)
            }),
            NewGroup(12, POSITION_SCRIPT, "tsps_widget_position", script(ints = 5, intArgs = 5) {
                for (index in 1..4) op(ILOAD, index)
                op(ILOAD, 0); op(IF_SETPOSITION)
            }),
            NewGroup(12, COLOUR_SCRIPT, "tsps_widget_colour", script(ints = 2, intArgs = 2) {
                op(ILOAD, 1); op(ILOAD, 0); op(IF_SETCOLOUR)
            }),
            NewGroup(12, MAP_FOCUS_SCRIPT, "tsps_map_focus", script(ints = 1, intArgs = 1) {
                op(ILOAD, 0); op(WORLDMAP_JUMPTOSOURCECOORD_INSTANT)
            }),
            NewGroup(12, NPC_BODY_SCRIPT, "tsps_widget_npc_body", script(ints = 2, intArgs = 2) {
                op(ILOAD, 0); op(ILOAD, 1); op(IF_SETNPCMODEL)
            }),
            // NPC, widget, offset X and Y, pitch, yaw, roll, zoom, orthographic
            NewGroup(12, NPC_PREVIEW_SCRIPT, "tsps_npc_preview", script(ints = 9, intArgs = 9) {
                op(ILOAD, 0); op(ILOAD, 1); op(IF_SETNPCMODEL)
                for (index in 2..7) op(ILOAD, index)
                op(ILOAD, 1); op(IF_SETMODELANGLE)
                op(ILOAD, 8); op(ILOAD, 1); op(IF_SETMODELORTHOG)
            }),
            NewGroup(12, HOVER_SCRIPT, "tsps_widget_hover", script(ints = 2, intArgs = 2) {
                // Capture the current colour so selected tabs and live updates keep their styling.
                push(UNHOVER_SCRIPT); op(ILOAD, 0); op(ILOAD, 1); op(ILOAD, 0); op(IF_GETCOLOUR)
                push("iii"); op(ILOAD, 0); op(IF_SETONMOUSELEAVE)
                op(ILOAD, 1); op(ILOAD, 0); op(IF_SETCOLOUR)
            }),
            NewGroup(12, UNHOVER_SCRIPT, "tsps_widget_unhover", script(ints = 3, intArgs = 3) {
                op(ILOAD, 0); op(IF_GETCOLOUR); op(ILOAD, 1); branch(IF_ICMPNE, "done")
                op(ILOAD, 2); op(ILOAD, 0); op(IF_SETCOLOUR)
                label("done")
            }),
        )
    }
}

private fun Iterable<com.google.gson.JsonElement>?.orEmptyObjects(): List<JsonObject> =
    this?.map { it.asJsonObject }.orEmpty()
