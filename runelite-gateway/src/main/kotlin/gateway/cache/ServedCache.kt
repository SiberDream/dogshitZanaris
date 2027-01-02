package gateway.cache

import com.google.gson.JsonParser

/**
 * The cache JS5 serves the official client: tsps's, with every world's patches
 * ([ClientCachePatches]), tsps's own sprites ([additions], from [CustomSprites]) and the content
 * data tsps sends its world's league characters ([ContentPatches]), which [source] reads from
 * tsps's /api/league-content: the body, "" when tsps serves none (no LeagueMode), null when tsps
 * can't be reached. [archives] reads tsps's /api/definition-archives the same way: the archived
 * definitions its seasonal events install ([ArchivedDefinitions]). [commandsLayout] reads the
 * shared layout for [CommandsWindow]. [nativeLayouts] reads the other registered native layouts.
 * [customItems] reads the cache-based item overrides from /api/custom-items.
 * [customItems] reads /api/custom-items for item definitions that can use existing cache models.
 * [refresh] reads the resources again and rebuilds when one
 * changes. A JS5 session opens with
 * the master index, so each client start refreshes, and a tsps restart into another league needs no
 * gateway restart. A client already running when an event installs its definitions gets them at its
 * next start. The resources are read independently. An unreadable body is reported once, and it
 * or a missing response (null) keeps what the resource last served.
 * Refresh runs on the master index request, and a throw there would close every client that starts
 * loading.
 */
class ServedCache(
    private val cache: Cache,
    private val additions: List<NewGroup> = emptyList(),
    private val archives: () -> String? = { "" },
    private val commandsLayout: () -> String? = { "" },
    nativeLayouts: Map<Int, () -> String?> = emptyMap(),
    customItems: () -> String? = { "" },
    private val source: () -> String?,
) {
    private val baseAdditions = additions + NativeInterface.actionsScript() + NativeKeyboardFocus.script() + CommandShortcuts.scripts()

    @Volatile
    var current: ClientCache = ClientCache(cache,
        ClientCachePatches.ALL + CommandShortcuts.patches(cache, commands = false, teleports = false), baseAdditions)
        private set

    /** The archived definitions [current] is served with. */
    @Volatile
    var definitions: ArchivedDefinitions.Result = ArchivedDefinitions.Result.NONE
        private set

    /** Wear-slot data for the custom items installed in [current]. */
    @Volatile
    var customObjs: Map<Int, ObjTypes.ObjType> = emptyMap()
        private set

    @Volatile
    var commandsAvailable = false
        private set

    @Volatile
    var nativeInterfaces: Map<Int, NativeInterface> = emptyMap()
        private set

    private val league = Resource("league content", ContentPatches.Result(emptyList(), emptyList()), source) { body ->
        val (league, content) = parse(body)
        val result = ContentPatches.of(cache, content)
        if (league == null) {
            println("JS5: tsps runs no league; the cache is served with every world's patches")
        } else {
            println(
                "JS5: league $league's content from tsps (${content.structs.size} structs, ${content.enums.size} enums, " +
                    "${content.dbRows.size} DB rows): ${result.patches.size} files patched",
            )
        }
        for (reason in content.skipped + result.skipped) println("JS5: left out $reason")
        if (league == 9) ContentPatches.Result(
            result.patches + ClientCachePatches.leagueXTaskCompletion + LeagueXRelicBuffs.patches(cache, content) + LeagueXRelics.patches(content),
            result.skipped,
        )
        else result
    }

    private val archived = Resource("archived definitions", ArchivedDefinitions.Result.NONE, archives) { body ->
        val result = ArchivedDefinitions.of(cache, body)
        if (result.patches.isNotEmpty()) println("JS5: archived definitions from tsps: ${result.patches.size} files patched, ${result.models.size} models added")
        for (reason in result.skipped) println("JS5: left out $reason")
        result
    }

    private val commands = Resource("commands interface", emptyList(), commandsLayout, CommandsWindow::groups)
    private val items = Resource("custom items", CustomItemPatches.Result(), customItems) { body ->
        CustomItemPatches.of(cache, body).also { result ->
            if (result.patches.isNotEmpty()) println("JS5: ${result.patches.size} cache-based custom items")
            for (reason in result.skipped) println("JS5: left out $reason")
        }
    }
    private val windows = nativeLayouts.mapValues { (id, fetch) ->
        Resource<NativeInterface?>("interface $id", null, fetch) { NativeInterface.read(id, it) }
    }

    @Synchronized
    fun refresh(): ClientCache {
        // Read independently, so an unavailable resource doesn't hold back the others.
        val leagueChanged = league.read()
        val archivedChanged = archived.read()
        val commandsChanged = commands.read()
        val itemsChanged = items.read()
        val windowsChanged = windows.values.map { it.read() }.any { it }
        if (!leagueChanged && !archivedChanged && !commandsChanged && !itemsChanged && !windowsChanged) return current
        try {
            val installed = archived.value
            val layouts = windows.mapNotNull { (id, resource) -> resource.value?.let { id to it } }.toMap()
            val layoutGroups = if (layouts.isEmpty()) emptyList()
                else layouts.values.flatMap { listOf(it.group) + it.scripts() } +
                    NativeInterface.scripts() + NativeList.scripts()
            val tooltipScripts = if (layouts.values.any { it.tooltipComponent != null }) NativeTooltip.scripts() else emptyList()
            val bestiary = NativeInterface.BESTIARY_MAP in layouts
            val shortcutPatches = CommandShortcuts.patches(cache, commands.value.isNotEmpty(), 30007 in layouts, bestiary)
            val pinPatches = if (bestiary) BestiaryMinimapPins.patches(cache) + BestiaryMapPins.patch() else emptyList()
            val pinGroups = if (bestiary) BestiaryMapPins.groups() + BestiaryMinimapPins.groups() else emptyList()
            current = ClientCache(cache,
                ClientCachePatches.ALL + league.value.patches + installed.patches + items.value.patches + shortcutPatches + pinPatches,
                baseAdditions + installed.models + commands.value + layoutGroups + tooltipScripts + pinGroups)
            definitions = installed
            customObjs = items.value.objs
            commandsAvailable = commands.value.isNotEmpty()
            nativeInterfaces = layouts
            if (commandsChanged && commandsAvailable) println("JS5: native commands interface installed")
            if (windowsChanged) println("JS5: native interfaces: ${layouts.keys.sorted().joinToString()}")
        } catch (e: Exception) {
            println("JS5: tsps's cache additions can't be served together, so the cache is served as before: ${e.toString().take(MAX_ERROR)}")
        }
        return current
    }

    /** One tsps resource: the last body read (so a body is reported once) and what the last one that could be read holds. */
    private class Resource<T>(private val name: String, none: T, private val fetch: () -> String?, private val parse: (String) -> T) {
        private var body = ""
        var value: T = none
            private set

        /** Whether a new body was read into [value]; null (tsps unreachable) or an unreadable body keeps the last. */
        fun read(): Boolean {
            val next = fetch() ?: return false
            if (next == body) return false
            body = next
            return try {
                value = parse(next)
                true
            } catch (e: Exception) {
                println("JS5: tsps's $name can't be read, so what it last served stays: ${e.toString().take(MAX_ERROR)}")
                false
            }
        }
    }

    companion object {
        private const val MAX_ERROR = 300

        /** A /api/league-content body: the league (null on a plain world) and its datasets. */
        fun parse(body: String): Pair<Int?, ContentData> {
            if (body.isBlank()) return null to ContentData.NONE
            val json = JsonParser.parseString(body).asJsonObject
            val league = json.get("league")?.takeUnless { it.isJsonNull }?.asInt
            return league to (json.getAsJsonArray("datasets")?.let(ContentData::parse) ?: ContentData.NONE)
        }
    }
}
