package gateway.cache

import com.google.gson.JsonObject
import gateway.cache.Op.*
import java.awt.image.BufferedImage

/** Bestiary diamonds and eight direction indicators on the revision-243 minimap. */
object BestiaryMinimapPins {
    private const val ARCHIVE = 3
    private const val ARROW = 30031
    private const val SECTORS = 8
    private const val SIZE = 11
    private const val TURN = 16384
    private const val HALF_SECTOR = TURN / SECTORS / 2
    const val CREATE = 30033
    const val TRACK = 30034
    private const val TICK = 30035
    private const val PROJECT = 30036

    private val minimaps = mapOf(161 to 30, 164 to 30, 548 to 22)

    data class Layer(val uid: Int, val minimap: Int)

    fun layer(cache: Cache, root: Int): Layer? {
        val minimap = minimaps[root] ?: return null
        val files = cache.table(ARCHIVE).groups[root]?.files ?: return null
        if (minimap !in files) return null
        return Layer((root shl 16) or (files.max() + 1), (root shl 16) or minimap)
    }

    fun patches(cache: Cache): List<FilePatch> = minimaps.keys.mapNotNull { root ->
        val layer = layer(cache, root) ?: return@mapNotNull null
        val minimap = cache.files(ARCHIVE, root)[layer.minimap and 0xffff] ?: return@mapNotNull null
        val geometry = java.nio.ByteBuffer.wrap(minimap)
        require(geometry.getShort(2).toInt() == 1338) { "Expected the stock minimap on gameframe $root" }
        val widget = JsonObject().apply {
            addProperty("type", 0)
            for ((index, field) in listOf("rawX", "rawY", "rawWidth", "rawHeight").withIndex()) {
                addProperty(field, geometry.getShort(4 + index * 2).toInt())
            }
            for ((index, field) in listOf("widthMode", "heightMode", "xPositionMode", "yPositionMode").withIndex()) {
                addProperty(field, geometry.get(12 + index).toInt())
            }
            addProperty("parentUid", geometry.getShort(16).toInt() and 0xffff)
        }
        FilePatch.added(ARCHIVE, root, layer.uid and 0xffff, NativeWidgetCodec.encode(widget))
    }

    fun groups() = listOf(
        NewGroup(8, ARROW, "tsps_bestiary_direction", arrow()),
        NewGroup(12, CREATE, "tsps_bestiary_minimap_create", script(ints = 4, intArgs = 4) {
            // Layer, slot, world coordinate (-1 for an arrow), selected.
            op(ILOAD, 0); push(5); op(ILOAD, 1); push(0); op(CC_CREATE)
            push(SIZE, SIZE, 0, 0); op(CC_SETSIZE)
            push(1); op(CC_SETHIDE)
            op(ILOAD, 2); push(0); branch(IF_ICMPLT, "arrow")
            op(ILOAD, 3); push(0); branch(IF_ICMPEQ, "pin")
            push(BestiaryMapPins.SELECTED_PIN); branch(JUMP, "sprite")
            label("arrow"); push(ARROW); branch(JUMP, "sprite")
            label("pin"); push(BestiaryMapPins.PIN)
            label("sprite"); op(CC_SETGRAPHIC)
            push(""); op(ILOAD, 2); op(APPEND_NUM); op(CC_SETOPBASE)
        }),
        NewGroup(12, TRACK, "tsps_bestiary_minimap_track", script(ints = 3, intArgs = 3) {
            // Layer, stock minimap component, pin count.
            push(""); op(ILOAD, 0); op(IF_SETOPBASE)
            op(ILOAD, 2); push(0); branch(IF_ICMPEQ, "stop")
            push(TICK); op(ILOAD, 0); op(ILOAD, 1); op(ILOAD, 2); push("iii")
            op(ILOAD, 0); op(IF_SETONTIMER); op(RETURN)
            label("stop"); push(-1); push(""); op(ILOAD, 0); op(IF_SETONTIMER)
        }),
        NewGroup(12, TICK, "tsps_bestiary_minimap_update", script(ints = 13, intArgs = 3, strings = 1) {
            // Cache the frame's camera, position and zoom once across all markers.
            op(COORD); op(ISTORE, 4)
            op(ILOAD, 4); op(COORDX); op(ISTORE, 5)
            op(ILOAD, 4); op(COORDY); op(ISTORE, 6)
            op(ILOAD, 4); op(COORDZ); op(ISTORE, 7)
            op(CAM_GETANGLE_YA); push(-8); op(MULTIPLY); op(ISTORE, 8)
            op(MINIMAP_GETZOOM); push(2); op(MAX); push(8); op(MIN); op(ISTORE, 9)
            op(ILOAD, 0); op(IF_GETWIDTH); push(2); op(DIV); op(ISTORE, 10)
            op(ILOAD, 0); op(IF_GETHEIGHT); push(2); op(DIV); op(ISTORE, 11)
            op(ILOAD, 10); op(ILOAD, 11); op(MIN); push(12); op(SUB); push(0); op(MAX); op(ISTORE, 12)
            op(ILOAD, 1); op(IF_GETHIDE); push(0); branch(IF_ICMPEQ, "start")
            push(0); op(ISTORE, 12)
            label("start")
            // A stationary frame can keep the widget positions calculated on the previous tick.
            push("")
            for (index in 4..12) {
                op(ILOAD, index); op(APPEND_NUM); push(":"); op(APPEND)
            }
            op(OSTORE, 0)
            op(ILOAD, 0); op(IF_GETOPBASE); op(OLOAD, 0); op(COMPARE); push(0); branch(IF_ICMPEQ, "done")
            op(OLOAD, 0); op(ILOAD, 0); op(IF_SETOPBASE)
            push(0); op(ISTORE, 3)
            label("arrows")
            findChild(3, "done")
            push(1); op(CC_SETHIDE)
            push(Int.MAX_VALUE.toString()); op(CC_SETOPBASE)
            increment(3)
            op(ILOAD, 3); push(SECTORS); branch(IF_ICMPLT, "arrows")
            label("points")
            op(ILOAD, 3); op(ILOAD, 2); push(SECTORS); op(ADD); branch(IF_ICMPGE, "done")
            findChild(3, "done")
            op(CC_GETOPBASE); op(SAFEPARSEINT); push(0); branch(IF_ICMPEQ, "bad")
            op(ISTORE, 4)
            op(ILOAD, 0); op(ILOAD, 4)
            for (index in 5..12) op(ILOAD, index)
            op(INVOKE, PROJECT)
            increment(3); branch(JUMP, "points")
            label("bad"); op(ISTORE, 4)
            label("done")
        }),
        NewGroup(12, PROJECT, "tsps_bestiary_minimap_project", script(ints = 16, intArgs = 10) {
            // Layer, coordinate, player X/Y/plane, camera angle, zoom, centre X/Y, radius.
            op(ILOAD, 9); push(0); branch(IF_ICMPEQ, "hide")
            op(ILOAD, 1); op(COORDZ); op(ILOAD, 4); branch(IF_ICMPNE, "hide")
            op(ILOAD, 1); op(COORDX); op(ILOAD, 2); op(SUB); op(ISTORE, 10)
            op(ILOAD, 3); op(ILOAD, 1); op(COORDY); op(SUB); op(ISTORE, 11)
            squared(10, 11); op(ISTORE, 12)
            op(ILOAD, 9); op(ILOAD, 6); op(DIV); push(2); op(ADD); op(ISTORE, 13)
            op(ILOAD, 12); op(ILOAD, 13); op(ILOAD, 13); op(MULTIPLY); branch(IF_ICMPGT, "edge")
            op(ILOAD, 10); op(ILOAD, 5); op(COS); op(MULTIPLY)
            op(ILOAD, 11); op(ILOAD, 5); op(SIN); op(MULTIPLY); op(SUB); pixels(); op(ISTORE, 13)
            op(ILOAD, 10); op(ILOAD, 5); op(SIN); op(MULTIPLY)
            op(ILOAD, 11); op(ILOAD, 5); op(COS); op(MULTIPLY); op(ADD); pixels(); op(ISTORE, 14)
            squared(13, 14); op(ILOAD, 9); op(ILOAD, 9); op(MULTIPLY); branch(IF_ICMPGT, "edge")
            position()
            op(RETURN)
            label("edge")
            push(1); op(CC_SETHIDE)
            op(ILOAD, 11); op(ILOAD, 10); op(ATAN2); op(ILOAD, 5); op(ADD); push(TURN * 2); op(ADD)
            push(TURN); op(MOD); op(ISTORE, 15)
            op(ILOAD, 15); push(HALF_SECTOR); op(ADD); push(TURN); op(MOD); push(TURN / SECTORS); op(DIV); op(ISTORE, 13)
            findChild(13, "done")
            op(CC_GETOPBASE); op(SAFEPARSEINT); push(0); branch(IF_ICMPEQ, "bad")
            op(ILOAD, 12); branch(IF_ICMPLE, "done")
            push(""); op(ILOAD, 12); op(APPEND_NUM); op(CC_SETOPBASE)
            op(ILOAD, 15); push(4); op(MULTIPLY); op(CC_SET2DANGLE)
            edgeOffset(COS, 13); edgeOffset(SIN, 14); position()
            op(RETURN)
            label("bad"); op(ISTORE, 12); op(RETURN)
            label("hide"); push(1); op(CC_SETHIDE)
            label("done")
        }),
    )

    fun commands(layer: Layer, points: List<Int>, focus: Int?, send: (Int, List<Int>) -> Unit) {
        send(TRACK, listOf(layer.uid, layer.minimap, 0))
        send(NativeList.CLEAR, listOf(layer.uid))
        if (points.isEmpty()) return
        for (index in 0 until SECTORS) send(CREATE, listOf(layer.uid, index, -1, 0))
        points.forEachIndexed { index, point ->
            send(CREATE, listOf(layer.uid, SECTORS + index, point, if (point == focus) 1 else 0))
        }
        send(TRACK, listOf(layer.uid, layer.minimap, points.size))
    }

    private fun Script.findChild(index: Int, missing: String) {
        op(ILOAD, 0); op(ILOAD, index); op(CC_FIND); push(0); branch(IF_ICMPEQ, missing)
    }

    private fun Script.increment(index: Int) {
        op(ILOAD, index); push(1); op(ADD); op(ISTORE, index)
    }

    private fun Script.squared(x: Int, y: Int) {
        op(ILOAD, x); op(ILOAD, x); op(MULTIPLY)
        op(ILOAD, y); op(ILOAD, y); op(MULTIPLY); op(ADD)
    }

    private fun Script.pixels() {
        op(ILOAD, 6); op(MULTIPLY); push(TURN); op(DIV)
    }

    private fun Script.edgeOffset(axis: Op, output: Int) {
        op(ILOAD, 15); op(axis); op(ILOAD, 9); op(MULTIPLY); push(TURN); op(DIV); op(ISTORE, output)
    }

    private fun Script.position() {
        for (axis in 0..1) {
            op(ILOAD, 7 + axis); op(ILOAD, 13 + axis); op(ADD); push(SIZE / 2); op(SUB)
        }
        push(0, 0); op(CC_SETPOSITION)
        push(0); op(CC_SETHIDE)
    }

    private fun arrow(): ByteArray {
        val arrow = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB)
        val graphics = arrow.createGraphics()
        try {
            val x = intArrayOf(1, 10, 1)
            val y = intArrayOf(1, 5, 9)
            graphics.color = java.awt.Color(0xdeaa56)
            graphics.fillPolygon(x, y, 3)
            graphics.color = java.awt.Color(0x3b2514)
            graphics.drawPolygon(x, y, 3)
        } finally {
            graphics.dispose()
        }
        return Sprites.encode(arrow)
    }
}
