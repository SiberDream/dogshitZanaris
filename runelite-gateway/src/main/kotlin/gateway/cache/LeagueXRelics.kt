package gateway.cache

import gateway.cache.Op.*

/** Nine-tier equivalents of the stock eight-selection CS2 helpers; mirrored in the browser. */
internal object LeagueXRelics {
    const val SELECTED_TIERS_VARP = 6402 // Unlock.LeagueRelics.js

    val patches = listOf(3697, 3180).map { id ->
        FilePatch.of(12, id, 0) { stock -> prefix(id).prependTo(stock) }
    }

    private fun prefix(id: Int) = Script().apply {
        push(204000); op(ENUM_GETOUTPUTCOUNT); push(9); branch(IF_ICMPNE, "stock")
        if (id == 3697) {
            op(ILOAD, 0); push(204100); branch(IF_ICMPLT, "stock")
            op(ILOAD, 0); push(204127); branch(IF_ICMPGE, "stock")
            op(GET_VARP, LeagueXRelicBuffs.ACTIVE_RELICS_VARP)
            op(ILOAD, 0); push(204100); op(SUB); op(TESTBIT); op(RETURN)
        } else {
            op(ILOAD, 0); push(1); branch(IF_ICMPNE, "scan")
            push(204018); op(RETURN)
            label("scan"); push(0); op(ISTORE, 8); push(-1); op(ISTORE, 5)
            label("loop"); op(ILOAD, 8); push(9); branch(IF_ICMPGE, "none")
            push(204010); op(ILOAD, 8); op(ADD); op(ISTORE, 4)
            op(GET_VARP, 2615); op(ILOAD, 4); push(877); op(STRUCT_PARAM); branch(IF_ICMPLT, "limit")
            op(ILOAD, 4); op(ISTORE, 5)
            op(GET_VARP, SELECTED_TIERS_VARP); op(ILOAD, 8); op(TESTBIT); push(0); branch(IF_ICMPEQ, "current")
            op(ILOAD, 8); push(1); op(ADD); op(ISTORE, 8); branch(JUMP, "loop")
            label("limit"); op(ILOAD, 1); push(0); branch(IF_ICMPEQ, "previous")
            label("current"); op(ILOAD, 4); op(RETURN)
            label("previous"); op(ILOAD, 5); op(RETURN)
            label("none"); push(-1); op(RETURN)
        }
        label("stock")
    }
}
