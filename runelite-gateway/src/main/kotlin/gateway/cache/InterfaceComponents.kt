package gateway.cache

import java.util.concurrent.ConcurrentHashMap

/**
 * Which interface components exist: each interface is a group of the interfaces archive, one
 * file per component. tsps still sends some 317-style flat widget ids (5857, 52029 ...), which
 * read as interface 0 with a component it doesn't have, and the official client throws on those.
 */
class InterfaceComponents(
    private val cache: Cache,
    private val commandsAvailable: () -> Boolean = { false },
    private val nativeInterface: (Int) -> NativeInterface? = { null },
) {
    private val groups = cache.table(INTERFACES_ARCHIVE).groups
    private val parents = ConcurrentHashMap<Int, Map<Int, Int>>()

    fun hasGroup(interfaceId: Int): Boolean =
        if (interfaceId == CommandsWindow.GROUP) commandsAvailable()
        else nativeInterface(interfaceId) != null || groups[interfaceId]?.files?.isNotEmpty() == true

    fun exists(interfaceId: Int, componentId: Int): Boolean =
        if (interfaceId == CommandsWindow.GROUP) componentId in 0..CommandsWindow.LAST_COMPONENT && commandsAvailable()
        else {
            val native = nativeInterface(interfaceId)
            if (native != null) componentId in native.components
            else groups[interfaceId]?.files?.binarySearch(componentId)?.let { it >= 0 } ?: false
        }

    fun exists(uid: Int): Boolean = exists(uid ushr 16, uid and 0xFFFF)

    /** The static widget parent; a mounted interface's parent is supplied by InterfaceTree. */
    fun parentOf(uid: Int): Int? {
        val group = uid ushr 16
        val component = uid and 0xffff
        if (group == CommandsWindow.GROUP) {
            return if (component != CommandsWindow.ROOT && exists(uid)) group shl 16 else null
        }
        nativeInterface(group)?.let { layout ->
            val parent = layout.widgets[component]?.number("parentUid", -1) ?: -1
            return if (parent == -1) null else (group shl 16) or (parent and 0xffff)
        }
        if (group !in groups) return null
        return parents.computeIfAbsent(group) {
            cache.files(INTERFACES_ARCHIVE, group).mapNotNull { (id, bytes) ->
                // IF3: version/type, geometry and four alignment bytes. IF1 instead has
                // type/button, geometry and opacity (WidgetLoader.decodeIf1/decodeIf3).
                val offset = if (bytes.firstOrNull()?.toInt() == -1) 16 else 13
                if (bytes.size < offset + 2) return@mapNotNull null
                val parent = ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
                if (parent == 0xffff) null else id to ((group shl 16) or parent)
            }.toMap()
        }[component]
    }

    private companion object {
        const val INTERFACES_ARCHIVE = 3
    }
}
