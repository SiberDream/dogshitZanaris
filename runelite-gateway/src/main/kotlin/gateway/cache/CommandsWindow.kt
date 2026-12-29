package gateway.cache

import com.google.gson.JsonParser

/** The TSPS commands modal, compiled from the same layout declaration the browser uses. */
object CommandsWindow {
    const val GROUP = 30004
    const val ROOT = 0
    const val LIST = 2
    const val SCROLLBAR = 3
    const val SEARCH_BOX = 4
    const val INPUT = 5
    const val STATUS = 6
    const val DATA = 7
    const val QUERY = 8
    const val INIT = 30004
    const val RENDER = 30005
    internal const val KEY = 30006
    internal const val FOCUS = 30007
    internal const val SCROLL = 30008
    internal const val LABEL = 30009
    internal const val LAST_COMPONENT = QUERY
    private const val INTERFACES = 3
    private const val CLIENT_SCRIPTS = 12

    internal fun uid(component: Int) = (GROUP shl 16) or component

    fun groups(body: String): List<NewGroup> {
        if (body.isBlank()) return emptyList()
        val definition = JsonParser.parseString(body).asJsonObject
        require(definition.number("groupId") == GROUP)
        val widgets = definition.getAsJsonArray("widgets").associate { it.asJsonObject.number("fileId") to it.asJsonObject }
        val shell = (ROOT..DATA).associateWith { NativeWidgetCodec.encode(widgets.getValue(it), allowActions = false, useScrollSize = false) }.toMutableMap()
        shell[QUERY] = NativeWidgetCodec.encode(widgets.getValue(DATA), allowActions = false, useScrollSize = false)
        val search = definition.getAsJsonObject("search")
        val list = definition.getAsJsonObject("list")
        val status = definition.getAsJsonObject("status")
        val row = widgets.getValue(list.number("iconStart"))
        return listOf(NewGroup(INTERFACES, GROUP, "tsps_commands", shell)) +
            CommandsScripts.build(search, list, status, row).map { (id, script) ->
                NewGroup(CLIENT_SCRIPTS, id, "tsps_commands_$id", script)
            }
    }

    /** A null-terminated native widget string with one searchable row per line. */
    fun rows(json: String): String = JsonParser.parseString(json).asJsonArray.joinToString(separator = "") {
        it.asJsonObject.get("name").asString.replace('\n', ' ').replace('\r', ' ').replace('\u0000', ' ') + "\n"
    }
}
