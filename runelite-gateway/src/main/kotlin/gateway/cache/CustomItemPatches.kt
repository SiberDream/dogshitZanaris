package gateway.cache

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Cache-based custom items from TSPS's /api/custom-items, served at their real item IDs. */
internal object CustomItemPatches {
    private const val CONFIG_ARCHIVE = 2
    private const val OBJ_GROUP = 10
    private val supportedFields = setOf("name", "examine", "isTradable", "inventoryActions", "subops")

    data class Result(
        val patches: List<FilePatch> = emptyList(),
        val objs: Map<Int, ObjTypes.ObjType> = emptyMap(),
        val skipped: List<String> = emptyList(),
    )

    fun of(cache: Cache, body: String): Result {
        if (body.isBlank()) return Result()
        val rows = JsonParser.parseString(body).asJsonArray
        if (rows.isEmpty) return Result()
        val originals = cache.files(CONFIG_ARCHIVE, OBJ_GROUP)
        val patches = mutableListOf<FilePatch>()
        val objs = mutableMapOf<Int, ObjTypes.ObjType>()
        val skipped = mutableListOf<String>()
        for (element in rows) {
            val row = element.asJsonObject
            val id = row.get("id").asInt
            try {
                require(id in 50000..65022 && id !in originals && id !in objs) { "ID is not free for a custom item" }
                val baseId = row.get("baseItemId")?.asInt
                val base = requireNotNull(baseId?.let(originals::get)) { "no installed base item" }
                require(!row.has("visuals") && !row.has("models")) { "requires custom models or materials" }
                val overrides = row.getAsJsonObject("objType")
                require(overrides.keySet().all(supportedFields::contains)) { "has unsupported fields" }
                val item = compile(base, overrides)
                objs[id] = ObjTypes.decode(item)
                patches += FilePatch.added(CONFIG_ARCHIVE, OBJ_GROUP, id, item)
            } catch (error: IllegalArgumentException) {
                skipped += "custom item $id: ${error.message}"
            } catch (error: IllegalStateException) {
                skipped += "custom item $id: ${error.message}"
            }
        }
        return Result(patches, objs, skipped)
    }

    private fun compile(base: ByteArray, overrides: JsonObject): ByteArray {
        val remove = mutableSetOf<Int>()
        val additions = cacheBytes {
            fun replaceString(opcode: Int, value: String) {
                require('\u0000' !in value) { "string contains NUL" }
                remove += opcode
                writeByte(opcode)
                write(value.toByteArray(DbTypes.CP1252))
                writeByte(0)
            }
            overrides.get("name")?.asString?.let { replaceString(2, it) }
            overrides.get("examine")?.asString?.let { replaceString(3, it) }
            overrides.get("isTradable")?.asBoolean?.let {
                remove += 15
                remove += 65
                writeByte(if (it) 65 else 15)
            }
            overrides.getAsJsonArray("inventoryActions")?.let { actions ->
                require(actions.size() == 5 && !actions[4].isJsonNull) { "cannot encode inventory actions" }
                remove += 35..39
                remove += 201 // The base item's conditional action labels.
                actions.forEachIndexed { index, action ->
                    if (!action.isJsonNull) replaceString(35 + index, action.asString)
                }
            }
            overrides.getAsJsonArray("subops")?.let { subops ->
                require(subops.isEmpty) { "has custom inventory suboptions" }
                remove += 43
                remove += 200
                remove += 202
            }
        }
        return ObjTypes.replaceFields(base, remove, additions)
    }
}
