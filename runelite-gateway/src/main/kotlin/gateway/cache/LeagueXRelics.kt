package gateway.cache

import gateway.cache.Op.*

/** Nine-tier equivalents of the stock eight-selection CS2 helpers; mirrored in the browser. */
internal object LeagueXRelics {
    const val SELECTED_TIERS_VARP = 6402 // Unlock.LeagueRelics.js
    private const val FIRST_RELIC_ENUM = 204030
    private const val TIER_COUNT = 9
    private const val RELICS_PER_TIER = 3

    /** The active-relic varp uses tier * 3 + slot - 1, independently of a relic's struct ID. */
    data class Relic(val bit: Int, val struct: ContentData.StructRow)

    fun catalog(content: ContentData): List<Relic> {
        val structs = content.structs.associateBy { it.id }
        return content.enums.filter { it.id in FIRST_RELIC_ENUM until FIRST_RELIC_ENUM + TIER_COUNT }
            .sortedBy { it.id }.flatMap { tier ->
                tier.entries.toSortedMap().map { (slot, id) ->
                    require(slot in 1..RELICS_PER_TIER) { "unexpected League X relic slot $slot in enum ${tier.id}" }
                    val struct = requireNotNull(structs[id]) { "missing League X relic struct $id" }
                    Relic((tier.id - FIRST_RELIC_ENUM) * RELICS_PER_TIER + slot - 1, struct)
                }
            }
    }

    fun patches(content: ContentData = ContentData.NONE): List<FilePatch> {
        val relics = catalog(content)
        return listOf(3697, 3180).map { id ->
            FilePatch.of(12, id, 0) { stock -> prefix(id, relics).prependTo(stock) }
        }
    }

    private fun prefix(id: Int, relics: List<Relic>) = Script().apply {
        push(204000); op(ENUM_GETOUTPUTCOUNT); push(9); branch(IF_ICMPNE, "stock")
        if (id == 3697) {
            // Imported relics retain their native IDs for spellbook scripts. Their selected
            // state still belongs to their League X slot, including permanent prestige picks.
            for ((bit, relic) in relics.filter { it.struct.id !in 204100..204126 }) {
                op(ILOAD, 0); push(relic.id); branch(IF_ICMPNE, "next-$bit")
                op(GET_VARP, LeagueXRelicBuffs.ACTIVE_RELICS_VARP); push(bit); op(TESTBIT); op(RETURN)
                label("next-$bit")
            }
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
