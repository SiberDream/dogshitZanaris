package gateway.cache

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import gateway.cache.Op.*

/** The TSPS command shortcuts on the three playable revision-243 gameframes. */
internal object CommandShortcuts {
    private const val INSTALL = 30027
    private const val KEY = 30028
    private const val CONTROL = 82
    private const val SHIFT = 81
    private const val ALT = 86
    private const val H = 53
    private const val SLASH = 73
    private const val T = 36
    private const val SEMICOLON = 57
    private const val EVENT_KEY_CODE = Int.MIN_VALUE + 8
    private val roots = listOf(548, 161, 164)

    fun patches(cache: Cache, commands: Boolean, teleports: Boolean, bestiary: Boolean = false): List<FilePatch> {
        return roots.mapNotNull { root ->
            val next = cache.table(3).groups[root]?.files?.maxOrNull()?.plus(1) ?: return@mapNotNull null
            val component = if (bestiary && BestiaryMinimapPins.layer(cache, root) != null) next + 1 else next
            val widget = JsonObject().apply {
                addProperty("type", 0)
                addProperty("parentUid", -1)
                addProperty("rawWidth", 1)
                addProperty("rawHeight", 1)
                add("onLoad", JsonArray().apply {
                    add(INSTALL)
                    add((root shl 16) or component)
                    add(if (commands) 1 else 0)
                    add(if (teleports) 1 else 0)
                })
            }
            FilePatch.added(3, root, component, NativeWidgetCodec.encode(widget))
        }
    }

    fun scripts(): List<NewGroup> = listOf(
        NewGroup(12, INSTALL, "tsps_install_command_shortcuts", script(ints = 3, intArgs = 3) {
            push(KEY, EVENT_KEY_CODE)
            op(ILOAD, 1); op(ILOAD, 2); push("iii")
            op(ILOAD, 0); op(IF_SETONKEY)
        }),
        NewGroup(12, KEY, "tsps_command_shortcut_key", script(ints = 3, intArgs = 3) {
            push(CONTROL); op(KEYHELD); push(1); branch(IF_ICMPNE, "done")
            push(SHIFT); op(KEYHELD); push(1); branch(IF_ICMPEQ, "done")
            push(ALT); op(KEYHELD); push(1); branch(IF_ICMPEQ, "done")
            op(ILOAD, 0); push(H); branch(IF_ICMPNE, "commands")
            push("home"); op(DOCHEAT); op(RETURN)
            label("commands")
            op(ILOAD, 0); push(SLASH); branch(IF_ICMPNE, "teleports")
            op(ILOAD, 1); push(1); branch(IF_ICMPNE, "done")
            push("commands"); op(DOCHEAT); op(RETURN)
            label("teleports")
            op(ILOAD, 0); push(T); branch(IF_ICMPEQ, "openTeleports")
            op(ILOAD, 0); push(SEMICOLON); branch(IF_ICMPNE, "done")
            label("openTeleports")
            op(ILOAD, 2); push(1); branch(IF_ICMPNE, "done")
            push("teleports"); op(DOCHEAT)
            label("done")
        }),
    )
}
