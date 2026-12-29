package gateway.cache

/**
 * Which interface components exist: each interface is a group of the interfaces archive, one
 * file per component. tsps still sends some 317-style flat widget ids (5857, 52029 ...), which
 * read as interface 0 with a component it doesn't have, and the official client throws on those.
 */
class InterfaceComponents(
    cache: Cache,
    private val commandsAvailable: () -> Boolean = { false },
    private val nativeInterface: (Int) -> NativeInterface? = { null },
) {
    private val groups = cache.table(INTERFACES_ARCHIVE).groups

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

    private companion object {
        const val INTERFACES_ARCHIVE = 3
    }
}
