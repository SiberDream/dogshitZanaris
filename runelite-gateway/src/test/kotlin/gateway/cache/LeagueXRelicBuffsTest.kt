package gateway.cache

import gateway.headless.TestCache
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer

class LeagueXRelicBuffsTest {
    @Test
    fun `ninth tier relics have buff rows and both selection helpers are extended`() {
        val cache = TestCache.cache
        val content = ContentData(
            listOf(ContentData.StructRow(204126, mapOf(879 to "Guardian", 884 to 1))),
            listOf(ContentData.EnumRow(204038, 'i', -1, mapOf(3 to 204126))),
            emptyList(),
        )
        val patches = LeagueXRelicBuffs.patches(cache, content)
        assertTrue(patches.any { it.archive == 2 && it.group == StructTypes.STRUCT_GROUP && it.file == 209626 })
        assertTrue(VarTypes(cache).hasVarp(LeagueXRelics.SELECTED_TIERS_VARP))
        assertTrue(VarTypes.VARP_ROOM > LeagueXRelics.SELECTED_TIERS_VARP)
        for (patch in LeagueXRelics.patches(content)) {
            val stock = cache.file(patch.archive, patch.group, patch.file)!!
            assertTrue(patch.change(stock).size > stock.size)
        }
    }

    @Test
    fun `both same-tier relics get native buff slots in both layouts`() {
        val cache = TestCache.cache
        val content = ContentData(
            listOf(
                ContentData.StructRow(204100, mapOf(879 to "Endless Harvest", 884 to 1)),
                ContentData.StructRow(204102, mapOf(879 to "Production Prodigy", 881 to 2)),
            ),
            listOf(ContentData.EnumRow(204030, 'i', -1, mapOf(1 to 204100, 3 to 204102))),
            emptyList(),
        )
        val patches = LeagueXRelicBuffs.patches(cache, content).associateBy { Triple(it.archive, it.group, it.file) }
        fun file(archive: Int, group: Int, id: Int): ByteArray =
            patches.getValue(Triple(archive, group, id)).change(cache.file(archive, group, id))

        val init = EnumDefinition.decode(file(2, EnumTypes.ENUM_GROUP, 4213))
        for ((id, name, sprite) in listOf(Triple(209600, "Endless Harvest", 1), Triple(209602, "Production Prodigy", 2))) {
            val buff = StructTypes.decode(file(2, StructTypes.STRUCT_GROUP, id))
            assertEquals(id, init.entries[buff.getValue(1275)])
            assertEquals(sprite, buff[1278])
            assertEquals(name, buff[1279])
            assertEquals(0, buff[1480], "The renderer must use this row's sprite instead of stock tier lookup")
            assertEquals(0, buff[1482], "The tooltip must use this row's name instead of stock tier lookup")
        }
        for (layoutId in listOf(4214, 3899)) {
            val stock = EnumDefinition.decode(cache.file(2, EnumTypes.ENUM_GROUP, layoutId)!!).entries.values
            val layout = EnumDefinition.decode(file(2, EnumTypes.ENUM_GROUP, layoutId)).entries.values
            assertEquals(stock.filterNot { it is Int && it in 5897..5904 }, layout.filterNot { it == 209600 || it == 209602 })
            assertTrue(layout.toList().windowed(2).contains(listOf(209600, 209602)))
        }
        assertTrue(VarTypes(cache).hasVarp(LeagueXRelicBuffs.ACTIVE_RELICS_VARP))
        for (script in listOf(5923, 5924)) {
            assertTrue(file(12, script, 0).size > cache.file(12, script, 0)!!.size)
        }
    }

    @Test
    fun `imported native relic IDs use their League X tier and slot for buff bits`() {
        val abundance = mapOf(879 to "Abundance", 884 to 1)
        val grimoire = mapOf(879 to "Grimoire", 884 to 2)
        val content = ContentData(
            listOf(
                ContentData.StructRow(1132, grimoire),
                ContentData.StructRow(204111, abundance),
                ContentData.StructRow(1124, abundance),
                ContentData.StructRow(204114, grimoire),
            ),
            listOf(
                ContentData.EnumRow(204034, 'J', -1, mapOf(3 to 1132)),
                ContentData.EnumRow(204033, 'J', -1, mapOf(3 to 1124)),
            ),
            emptyList(),
        )
        val patches = LeagueXRelicBuffs.patches(TestCache.cache, content)
        val buffs = patches.filter { it.archive == 2 && it.group == StructTypes.STRUCT_GROUP }
        assertEquals(listOf(209611, 209614), buffs.map { it.file })
        assertEquals(listOf("Abundance", "Grimoire"), buffs.map { StructTypes.decode(it.change(null))[1279] })

        val selection = LeagueXRelics.patches(content).single { it.group == 3697 }
            .change(script(ints = 1, intArgs = 1) { push(-1) })
        for ((id, bit) in listOf(1124 to 11, 1132 to 14, 204111 to 11, 204114 to 14)) {
            assertEquals(0, selected(selection, id, 0))
            assertEquals(1, selected(selection, id, 1 shl bit))
            assertEquals(0, selected(selection, id, 1 shl (bit + 1)))
            assertEquals(-1, selected(selection, id, -1, tiers = 8), "other leagues keep the stock helper")
        }
        assertEquals(-1, selected(selection, 999, -1), "unrelated structs keep the stock helper")
    }

    /** Execute the selection prelude against a stock fallback that returns -1. */
    private fun selected(script: ByteArray, relic: Int, mask: Int, tiers: Int = 9): Int {
        val input = ByteBuffer.wrap(script)
        val footer = script.size - 2 - (input.getShort(script.size - 2).toInt() and 0xffff) - 16
        input.position(1)
        val instructions = mutableListOf<Pair<Int, Int>>()
        while (input.position() < footer) {
            val opcode = input.short.toInt() and 0xffff
            instructions += opcode to if (opcode >= 100 || opcode == Op.RETURN.id) input.get().toInt() else input.int
        }
        val stack = mutableListOf<Int>()
        var pc = 0
        repeat(instructions.size) {
            val (opcode, operand) = instructions[pc++]
            when (opcode) {
                Op.ICONST.id -> stack += operand
                Op.ILOAD.id -> { assertEquals(0, operand); stack += relic }
                Op.GET_VARP.id -> { assertEquals(6399, operand); stack += mask }
                Op.ENUM_GETOUTPUTCOUNT.id -> { assertEquals(204000, stack.removeLast()); stack += tiers }
                Op.IF_ICMPNE.id, Op.IF_ICMPLT.id, Op.IF_ICMPGE.id -> {
                    val right = stack.removeLast()
                    val left = stack.removeLast()
                    val jump = when (opcode) {
                        Op.IF_ICMPNE.id -> left != right
                        Op.IF_ICMPLT.id -> left < right
                        else -> left >= right
                    }
                    if (jump) pc += operand
                }
                Op.SUB.id -> { val right = stack.removeLast(); stack += stack.removeLast() - right }
                Op.TESTBIT.id -> { val bit = stack.removeLast(); stack += (stack.removeLast() ushr bit) and 1 }
                Op.RETURN.id -> return stack.single()
                else -> error("unexpected selection opcode $opcode")
            }
        }
        error("selection helper did not return")
    }
}
