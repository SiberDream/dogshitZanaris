package gateway.cache

import gateway.cache.Op.*
import java.nio.ByteBuffer

/** Display Relics has one stock buff per tier. League X uses one per selectable relic. */
internal object LeagueXRelicBuffs {
    const val ACTIVE_RELICS_VARP = 6399 // Unlock.LeagueRelics.js
    private const val RELIC_BUFF_BASE = 209600
    private const val RELIC_CATALOG_BASE = 204100
    private const val RELIC_COUNT_WITH_RETIRED = 27
    private const val CONFIG_ARCHIVE = 2
    private const val CLIENT_SCRIPTS = 12
    private const val BUFF_VALUE = 5923
    private const val BUFF_LISTENER = 5924
    private const val BUFF_UPDATE = 5933
    private const val BUFF_INIT_ENUM = 4213
    private val BUFF_LAYOUT_ENUMS = listOf(4214, 3899)
    private val STOCK_RELIC_BUFFS = 5897..5904
    private const val LOOK_UP_TIER_SPRITE = 1480
    private const val LOOK_UP_TIER_TOOLTIP = 1482
    private const val DISPLAY_RELICS_HIDDEN = 12383
    private const val DISPLAY_RELICS_SETTINGS_VARP = 1734

    fun patches(cache: Cache, content: ContentData): List<FilePatch> {
        val listed = content.enums.asSequence().filter { it.id in 204030..204038 }
            .flatMap { it.entries.values.asSequence().filterIsInstance<Int>() }.toSet()
        if (listed.isEmpty()) return emptyList()
        val catalog = content.structs.filter { it.id in listed }.sortedBy { it.id }
        require(catalog.map { it.id }.toSet() == listed) { "missing League X relic structs" }
        val ids = catalog.map { buffId(it.id) }
        val slots = EnumDefinition.decode(requireNotNull(cache.file(CONFIG_ARCHIVE, EnumTypes.ENUM_GROUP, BUFF_INIT_ENUM))).entries.size
        val template = StructTypes.decode(requireNotNull(cache.file(CONFIG_ARCHIVE, StructTypes.STRUCT_GROUP, STOCK_RELIC_BUFFS.first)))
        val structs = catalog.mapIndexed { index, relic ->
            val name = relic.params.getValue(879) as String
            val sprite = (relic.params[884] ?: relic.params.getValue(881)) as Int
            // The stock tier lookups only recognize the original buff slots. Custom rows supply
            // their own sprite and tooltip, including when a tier has several active relics.
            val params = template + mapOf(
                1275 to slots + index, 1278 to sprite, 1279 to name,
                LOOK_UP_TIER_SPRITE to 0, LOOK_UP_TIER_TOOLTIP to 0,
            )
            FilePatch.added(CONFIG_ARCHIVE, StructTypes.STRUCT_GROUP, ids[index], StructTypes.encode(params))
        }
        return listOf(
            FilePatch.of(CONFIG_ARCHIVE, EnumTypes.ENUM_GROUP, BUFF_INIT_ENUM) { original ->
                val enum = EnumDefinition.decode(original)
                require(enum.entries.keys == (0 until enum.entries.size).toSet()) { "unexpected buff init slots" }
                val entries = enum.entries + ids.mapIndexed { index, id -> enum.entries.size + index to id }
                enum.copy(entries = entries).encode()
            },
            FilePatch.of(CLIENT_SCRIPTS, BUFF_VALUE, 0, ::patchValue),
            FilePatch.of(CLIENT_SCRIPTS, BUFF_LISTENER, 0, ::patchListener),
        ) + BUFF_LAYOUT_ENUMS.map { enumId ->
            FilePatch.of(CONFIG_ARCHIVE, EnumTypes.ENUM_GROUP, enumId) { original ->
                val enum = EnumDefinition.decode(original)
                val rows = enum.entries.toSortedMap().values.toList()
                val first = rows.indexOf(STOCK_RELIC_BUFFS.first)
                require(first >= 0 && rows.subList(first, first + STOCK_RELIC_BUFFS.count()) == STOCK_RELIC_BUFFS.toList()) {
                    "unexpected relic rows in buff layout $enumId"
                }
                val layout = rows.take(first) + ids + rows.drop(first + STOCK_RELIC_BUFFS.count())
                enum.copy(entries = layout.withIndex().associate { it.index to it.value }).encode()
            }
        } + structs
    }

    private fun buffId(catalogId: Int): Int {
        val slot = catalogId - RELIC_CATALOG_BASE
        require(slot in 0 until RELIC_COUNT_WITH_RETIRED) { "unexpected relic struct $catalogId" }
        return RELIC_BUFF_BASE + slot
    }

    private fun Script.onlyRelicBuffs() {
        op(ILOAD, 0); push(RELIC_BUFF_BASE); branch(IF_ICMPLT, "stock")
        op(ILOAD, 0); push(RELIC_BUFF_BASE + RELIC_COUNT_WITH_RETIRED); branch(IF_ICMPGE, "stock")
    }

    internal fun patchValue(stock: ByteArray): ByteArray {
        val header = ByteBuffer.wrap(stock)
        require(header.getShort(1).toInt() == ICONST.id && header.getInt(3) == 0 && header.getShort(7).toInt() == ISTORE.id)
        return Script().apply {
            onlyRelicBuffs()
            op(GET_VARBIT, DISPLAY_RELICS_HIDDEN); push(1); branch(IF_ICMPEQ, "hidden")
            op(GET_VARP, ACTIVE_RELICS_VARP)
            op(ILOAD, 0); push(RELIC_BUFF_BASE); op(SUB); op(TESTBIT); op(RETURN)
            label("hidden"); push(0); op(RETURN)
            label("stock")
        }.prependTo(stock)
    }

    internal fun patchListener(stock: ByteArray): ByteArray {
        val header = ByteBuffer.wrap(stock)
        require(header.getShort(1).toInt() == ILOAD.id && header.getInt(3) == 0 && header.getShort(7).toInt() == 60)
        return Script().apply {
            onlyRelicBuffs()
            push(BUFF_UPDATE); op(ILOAD, 0)
            push(ACTIVE_RELICS_VARP, DISPLAY_RELICS_SETTINGS_VARP, 2); push("iY")
            op(CC_SETONVARTRANSMIT); op(RETURN)
            label("stock")
        }.prependTo(stock)
    }
}
