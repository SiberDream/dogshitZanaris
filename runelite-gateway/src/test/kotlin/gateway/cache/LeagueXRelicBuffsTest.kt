package gateway.cache

import gateway.headless.TestCache
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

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
        for (patch in LeagueXRelics.patches) {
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
            listOf(ContentData.EnumRow(204030, 'i', -1, mapOf(0 to 204100, 1 to 204102))),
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
}
