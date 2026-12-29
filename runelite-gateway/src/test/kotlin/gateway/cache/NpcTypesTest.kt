package gateway.cache

import gateway.headless.TestCache
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NpcTypesTest {
    private val types = NpcTypes(TestCache.cache)

    @Test
    fun `an npc's body models come from its config`() {
        val rat = types.models(GIANT_RAT)
        assertTrue(rat.isNotEmpty() && rat.all { it in 0..0xFFFF }, "giant rat models $rat")
        assertEquals(emptyList<Int>(), types.models(Int.MAX_VALUE), "no such npc")
    }

    @Test
    fun `every npc config decodes to its last byte`() {
        val failed = types.ids.mapNotNull { id -> runCatching { types.decodeStrict(id) }.exceptionOrNull()?.let { "$id: ${it.message}" } }
        assertEquals(emptyList<String>(), failed.take(10), "${failed.size} of ${types.ids.size} failed")
    }

    @Test
    fun `native npc thumbnails fit their tighter axis and account for model size`() {
        val zoom = NpcIconZoom(TestCache.cache, types)
        val rat = zoom.fit(GIANT_RAT, true, 154, 80, 500)
        val graardor = zoom.fit(GENERAL_GRAARDOR, true, 154, 80, 500)
        val unknown = zoom.fit(Int.MAX_VALUE, true, 154, 80, 500)
        assertTrue(rat in 500 until unknown, "giant rat uses its cache mesh rather than the fallback")
        assertTrue(graardor > rat, "Graardor needs more camera distance than a giant rat")
        assertTrue(zoom.fit(GENERAL_GRAARDOR, true, 154, 40, 500) > graardor)
        assertTrue(zoom.fit(GENERAL_GRAARDOR, true, 40, 80, 500) > graardor)
    }

    @Test
    fun `Bestiary shows the actual projected silhouette at card scale`() {
        val zoom = NpcIconZoom(TestCache.cache, types)
        val perspective = zoom.fit(GENERAL_GRAARDOR, true, 154, 86, 500)
        val card = zoom.preview(GENERAL_GRAARDOR, 154, 86, 160, 256, 500)
        assertTrue(card.orthographic, "Graardor uses the fitted silhouette: $card")
        assertTrue(card.zoom < perspective / 2, "the old zoom $perspective left most of the card empty: $card")
        assertTrue(card.offsetY > 0, "the off-centre model is centred in the preview: $card")
        assertTrue(zoom.preview(GENERAL_GRAARDOR, 154, 43, 160, 256, 500).zoom > card.zoom)
        assertTrue(zoom.preview(GENERAL_GRAARDOR, 34, 86, 160, 256, 500).zoom > card.zoom)
        assertTrue(zoom.preview(GIANT_RAT, 154, 86, 160, 256, 500).zoom < card.zoom)
    }

    private companion object {
        const val GIANT_RAT = 2854
        const val GENERAL_GRAARDOR = 2215
    }
}
