package gateway.cache

import gateway.cache.Op.*

/** The client-local keyboard locks read by stock script 1701, released with their interface. */
internal object NativeKeyboardFocus {
    const val RESET_SCRIPT = 30051
    const val RESTORE_TYPING = 6123
    const val RESTORE_CRAFTING_TYPING = 6125
    const val RESTORE_CHAT_INPUT = 2158
    val settingsGroups = setOf(134, 621)

    /** Groups sharing one lock must preserve it when one directly replaces the other. */
    private val locks = listOf(setOf(595), setOf(980), setOf(558), settingsGroups, setOf(312, 698), setOf(446, 6))
    // The legacy Collection interface's root is component 87; the other owners use root 0.
    val roots = locks.flatten().associateWith { if (it == 621) 87 else 0 }

    fun released(group: Int, replacement: Int?): Boolean =
        locks.any { group in it && replacement !in it }

    fun script(): NewGroup = NewGroup(12, RESET_SCRIPT, "tsps_release_keyboard_focus", script(ints = 1, intArgs = 1) {
        // These varcs have no stock setter that can be called without a live search widget.
        for ((group, varc) in listOf(595 to 190, 980 to 435, 558 to 1596)) {
            op(ILOAD, 0); push(group); branch(IF_ICMPNE, "next$group")
            push(0); op(SET_VARC_INT, varc)
            if (group == 595) op(SETKEYINPUTMODE_ALL)
            label("next$group")
        }
    })
}
