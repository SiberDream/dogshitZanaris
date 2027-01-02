package gateway.cache

import gateway.config.GatewayConfig
import gateway.session.InterfaceTree
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class InterfaceComponentsTest {
    private val cache = Cache.open(GatewayConfig.load().cacheDirectory)

    @Test
    fun `cache parents connect both modal mounts to their shared gameframe ancestor on every layout`() {
        val components = InterfaceComponents(cache)
        val tree = InterfaceTree(EnumTypes(cache))
        for ((root, ancestor) in listOf(161 to 15, 548 to 10, 164 to 15)) {
            tree.setRoot(root)
            for (slot in listOf(16, 18)) {
                val target = tree.remap((161 shl 16) or slot)
                assertEquals((root shl 16) or ancestor, components.parentOf(target), "root $root slot $slot")
                // A second read follows the lazily cached group map too.
                assertEquals((root shl 16) or ancestor, components.parentOf(target))
            }
        }
        assertEquals(null, components.parentOf((161 shl 16) or 65000))
        assertEquals(null, components.parentOf((65000 shl 16) or 0))
    }

    @Test
    fun `generated native parents use their current declaration and Commands children use its root`() {
        val group = 30007
        val base = group shl 16
        val layout = checkNotNull(NativeInterface.read(group, """
            {"groupId":30007,"widgets":[
              {"fileId":0,"type":0,"parentUid":-1},
              {"fileId":1,"type":0,"parentUid":$base},
              {"fileId":2,"type":4,"parentUid":${base or 1}}
            ]}
        """.trimIndent()))
        val components = InterfaceComponents(cache, commandsAvailable = { true },
            nativeInterface = { layout.takeIf { _ -> it == group } })
        assertEquals(null, components.parentOf(base))
        assertEquals(base, components.parentOf(base or 1))
        assertEquals(base or 1, components.parentOf(base or 2))
        assertEquals(null, components.parentOf(base or 65000))
        assertEquals(null, components.parentOf(CommandsWindow.uid(CommandsWindow.ROOT)))
        assertEquals(CommandsWindow.uid(CommandsWindow.ROOT), components.parentOf(CommandsWindow.uid(CommandsWindow.INPUT)))
        assertEquals(CommandsWindow.uid(CommandsWindow.ROOT), components.parentOf(CommandsWindow.uid(CommandsWindow.QUERY)))
    }
}
