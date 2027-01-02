package gateway.session

import gateway.cache.Cache
import gateway.cache.EnumTypes
import gateway.cache.VarTypes
import gateway.config.GatewayConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class InterfaceTreeTest {
    private val cache = Cache.open(GatewayConfig.load().cacheDirectory)

    @Test
    fun `mounts on the resizable root move to the active root's component`() {
        val tree = InterfaceTree(EnumTypes(cache))
        val mainModal = (161 shl 16) or 16
        assertEquals(mainModal, tree.remap(mainModal))
        tree.setRoot(FIXED_ROOT)
        assertEquals((FIXED_ROOT shl 16) or 41, tree.remap(mainModal))
        // The login root (165) has the main modal elsewhere; the welcome screen goes on its own slot.
        tree.setRoot(InterfaceTree.LOGIN_ROOT)
        assertEquals((InterfaceTree.LOGIN_ROOT shl 16) or 14, tree.remap(mainModal))
        tree.gameframe(CHATBOX, mounted = true)
        tree.setRoot(FIXED_ROOT)
        assertEquals(listOf(tree.remap(CHATBOX, InterfaceTree.LOGIN_ROOT) to tree.remap(CHATBOX)), tree.moves(InterfaceTree.LOGIN_ROOT))
        // Components on other interfaces stay where they are.
        assertEquals((149 shl 16) or 0, tree.remap((149 shl 16) or 0))
    }

    @Test
    fun `targeted mounts keep their destination across roots and nested mounts stay inside their parent`() {
        val tree = InterfaceTree(EnumTypes(cache))
        val modal = (161 shl 16) or 16
        val nested = (30007 shl 16) or 2
        tree.gameframe(modal, mounted = true)
        tree.mounted(modal, 30007)
        tree.mounted(nested, 300)
        for (root in listOf(548, 164, 165, 161)) {
            val from = tree.root
            val source = tree.remap(modal)
            tree.setRoot(root)
            assertEquals(listOf(source to tree.remap(modal)), tree.moves(from))
            assertEquals(30007, tree.groupAt(tree.remap(modal)))
            assertEquals(null, tree.groupAt(source), "the old root no longer owns the modal")
            assertEquals(300, tree.groupAt(nested))
        }
        assertEquals(nested, tree.targetOf(300), "a child's mount is not a gameframe component")
        assertEquals(modal, tree.targetOf(30007))
        tree.setRoot(FIXED_ROOT)
        assertEquals(emptyList<Pair<Int, Int>>(), tree.moves(161), "closing the group removes its root move")
    }

    @Test
    fun `an untargeted modal replaces the targeted modal after a root switch`() {
        val tree = InterfaceTree(EnumTypes(cache))
        val modal = (161 shl 16) or 16
        tree.gameframe(modal, mounted = true)
        tree.mounted(modal, 30007)
        tree.setRoot(FIXED_ROOT)
        val target = tree.modalOpened(12)
        assertEquals(12, tree.groupAt(target))
        assertEquals(null, tree.targetOf(30007), "closing the replaced group cannot close the new modal")
        assertEquals(target, tree.targetOf(12))
        tree.setRoot(161)
        assertEquals(emptyList<Pair<Int, Int>>(), tree.moves(FIXED_ROOT))
    }

    @Test
    fun `detaching a parent forgets descendants and keeps unrelated windows`() {
        val tree = InterfaceTree(EnumTypes(cache))
        val modal = tree.modalOpened(30009)
        val child = (30009 shl 16) or 2
        val grandchild = (595 shl 16) or 4
        val floater = (161 shl 16) or 18
        tree.mounted(child, 595)
        tree.mounted(grandchild, 134)
        tree.gameframe(floater, true)
        tree.mounted(floater, 980)
        assertEquals(listOf(30009, 595, 134), tree.groupsAtOrBelow(modal))
        tree.gameframe(modal, false)
        assertEquals(30009, tree.unmounted(modal), "untargeted modals remain discoverable until detached")
        for (group in listOf(30009, 595, 134)) assertEquals(null, tree.targetAt(group))
        assertEquals(null, tree.groupAt(child))
        assertEquals(null, tree.groupAt(grandchild))
        assertEquals(980, tree.groupAt(floater))
        assertEquals(floater, tree.targetOf(980))
    }

    @Test
    fun `varbits are written into their varp`() {
        val varps = VarpMirror(VarTypes(cache))
        // Varbit 25 is bit 22 of varp 1575.
        varps.setVarp(1575, 0b11)
        varps.setVarbit(25, 1)
        assertEquals(0b11 or (1 shl 22), varps[1575])
        assertEquals(1, varps.getVarbit(25))
        // Varps past the client's count (tsps's own GE state) aren't sent.
        assertEquals(null, varps.setVarp(7900, 1))
    }

    private companion object {
        const val FIXED_ROOT = 548
        /** Where tsps mounts the chatbox (162). */
        const val CHATBOX = (161 shl 16) or 96
    }
}
