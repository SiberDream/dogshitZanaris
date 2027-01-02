package gateway.session

import gateway.cache.EnumTypes

/**
 * Which top-level interface the client has and where interfaces are mounted on it.
 *
 * tsps addresses every gameframe mount by its component on the resizable root (161) and lets
 * the browser move it to the active root. The official client needs the real component, which
 * the cache's per-root redirect enums give.
 */
class InterfaceTree(private val enums: EnumTypes) {
    var root: Int = RESIZABLE_ROOT
        private set

    /** Group → the component it is mounted on, for WIDGET_OPEN/WIDGET_CLOSE, which carry none. */
    private val mounts = HashMap<Int, Int>()

    /** The resizable-root components tsps has mounted something on (the gameframe), kept across roots. */
    private val gameframe = LinkedHashSet<Int>()

    /**
     * Group → the resizable-root component of a WIDGET_OPEN modal, kept across roots: the client
     * leaves an open modal where it was when the root changes, so it moves with the gameframe.
     */
    private val modals = HashMap<Int, Int>()

    fun setRoot(group: Int) {
        val destinations = (gameframe + modals.values).associate { remap(it) to remap(it, group) }
        mounts.replaceAll { _, target -> destinations[target] ?: target }
        root = group
    }

    /** [uid] on the active root, when it addresses a resizable-root component. */
    fun remap(uid: Int): Int = remap(uid, root)

    /** [uid] on [onRoot], when it addresses a resizable-root component. */
    fun remap(uid: Int, onRoot: Int): Int {
        if (uid ushr 16 != RESIZABLE_ROOT || onRoot == RESIZABLE_ROOT) return uid
        val redirect = REDIRECT_ENUM_BY_ROOT[onRoot] ?: return uid
        return enums[redirect][uid] ?: uid
    }

    /** tsps mounted a group on resizable-root component [uid], or (false) closed it. */
    fun gameframe(uid: Int, mounted: Boolean) {
        if (uid ushr 16 != RESIZABLE_ROOT) return
        if (mounted) gameframe += uid else gameframe -= uid
    }

    /** Each gameframe mount and modal as it sits on [from] and on the active root, where the two differ. */
    fun moves(from: Int): List<Pair<Int, Int>> =
        (gameframe + modals.values).map { remap(it, from) to remap(it) }.filter { (source, target) -> source != target }

    fun mounted(target: Int, group: Int) {
        mounts[group] = target
    }

    /** The group currently at a physical destination on the active root (or in another group). */
    fun groupAt(target: Int): Int? = mounts.entries.firstOrNull { it.value == target }?.key
        ?: modals.entries.firstOrNull { remap(it.value) == target }?.key

    /** A physical destination without changing ownership, for cleanup before detaching its tree. */
    fun targetAt(group: Int): Int? = mounts[group] ?: modals[group]?.let(::remap)

    /** The outgoing interface and every interface mounted inside it, parents first. */
    fun groupsAtOrBelow(target: Int): List<Int> {
        val first = groupAt(target) ?: return emptyList()
        val groups = linkedSetOf(first)
        val pending = ArrayDeque<Int>()
        pending.add(first)
        while (pending.isNotEmpty()) {
            val parent = pending.removeFirst()
            for ((group, mount) in mounts) {
                if (mount ushr 16 == parent && groups.add(group)) pending.add(group)
            }
        }
        return groups.toList()
    }

    fun unmounted(target: Int): Int? {
        val groups = groupsAtOrBelow(target)
        for (group in groups) {
            mounts.remove(group)
            modals.remove(group)
        }
        return groups.firstOrNull()
    }

    /** tsps's untargeted WIDGET_OPEN of [group]: it goes in the main modal area, which this returns, replacing any modal there. */
    fun modalOpened(group: Int): Int {
        val uid = (RESIZABLE_ROOT shl 16) or MAIN_MODAL
        unmounted(remap(uid))
        gameframe.remove(uid)
        modals[group] = uid
        return remap(uid)
    }

    /** Where [group] is mounted on the active root, for WIDGET_CLOSE; it is forgotten. */
    fun targetOf(group: Int): Int? {
        val target = targetAt(group) ?: return null
        unmounted(target)
        gameframe.removeAll { remap(it) == target }
        return target
    }

    companion object {
        const val RESIZABLE_ROOT = 161
        private const val MAIN_MODAL = 16

        /** Cache enums mapping each 161 component to a root's (the client's own pane redirects). */
        private val REDIRECT_ENUM_BY_ROOT = mapOf(548 to 1129, 164 to 1131, LOGIN_ROOT to 1132, 601 to 1745)

        /** The root live logs in to, which holds the welcome screen at [WELCOME_SLOT]. */
        const val LOGIN_ROOT = 165
        const val WELCOME_SLOT = 40
    }
}
