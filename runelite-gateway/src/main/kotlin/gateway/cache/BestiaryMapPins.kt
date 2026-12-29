package gateway.cache

import com.google.gson.JsonObject
import gateway.cache.Op.*
import java.awt.image.BufferedImage
import kotlin.math.abs

/** A transparent layer above the revision-243 world map canvas (595:8, a child of 595:7). */
internal object BestiaryMapPins {
    const val MAP = 595
    private const val CANVAS_PARENT = 7
    private const val LAYER = 43
    const val UID = (MAP shl 16) or LAYER
    const val CREATE = 30029
    private const val PROJECT = 30030
    const val TRACK = 30031
    private const val TICK = 30032
    const val PIN = 30029
    const val SELECTED_PIN = 30030
    private const val SIZE = 11
    private const val RADIUS = SIZE / 2

    fun patch() = FilePatch.added(3, MAP, LAYER, NativeWidgetCodec.encode(JsonObject().apply {
        addProperty("type", 0)
        addProperty("parentUid", (MAP shl 16) or CANVAS_PARENT)
        addProperty("widthMode", 1)
        addProperty("heightMode", 1)
    }))

    fun groups() = listOf(
        NewGroup(8, PIN, "tsps_bestiary_pin", diamond(0xffdeaa56.toInt())),
        NewGroup(8, SELECTED_PIN, "tsps_bestiary_selected_pin", diamond(0xfffff0ae.toInt())),
        NewGroup(12, CREATE, "tsps_bestiary_create_pin", script(ints = 3, intArgs = 3) {
            push(UID, 5); op(ILOAD, 0); push(0); op(CC_CREATE)
            push(SIZE, SIZE, 0, 0); op(CC_SETSIZE)
            push(1); op(CC_SETHIDE)
            op(ILOAD, 2); push(0); branch(IF_ICMPEQ, "ordinary")
            push(SELECTED_PIN); branch(JUMP, "sprite")
            label("ordinary"); push(PIN)
            label("sprite"); op(CC_SETGRAPHIC)
            push(""); op(ILOAD, 1); op(APPEND_NUM); op(CC_SETOPBASE)
        }),
        NewGroup(12, TRACK, "tsps_bestiary_track_pins", script(ints = 1, intArgs = 1) {
            op(ILOAD, 0); push(0); branch(IF_ICMPEQ, "stop")
            push(TICK); op(ILOAD, 0); push("i"); widget(IF_SETONTIMER, UID); op(RETURN)
            label("stop"); push(-1); push(""); widget(IF_SETONTIMER, UID)
        }),
        NewGroup(12, TICK, "tsps_bestiary_update_pins", script(ints = 3, intArgs = 1) {
            push(0); op(ISTORE, 1)
            label("next")
            op(ILOAD, 1); op(ILOAD, 0); branch(IF_ICMPGE, "done")
            push(UID); op(ILOAD, 1); op(CC_FIND); push(0); branch(IF_ICMPEQ, "done")
            op(CC_GETOPBASE); op(SAFEPARSEINT); op(ISTORE, 2)
            op(ILOAD, 2); push(0); branch(IF_ICMPEQ, "bad")
            op(INVOKE, PROJECT)
            op(ILOAD, 1); push(1); op(ADD); op(ISTORE, 1); branch(JUMP, "next")
            label("bad"); op(ISTORE, 2)
            label("done")
        }),
        NewGroup(12, PROJECT, "tsps_bestiary_project_pin", script(ints = 10, intArgs = 1) {
            // Source coordinate, position in the area, centre, visible tiles, pixels.
            op(WORLDMAP_ISLOADED); push(0); branch(IF_ICMPEQ, "hide")
            op(ILOAD, 0); op(WORLDMAP_GETDISPLAYCOORD); op(ISTORE, 3); op(ISTORE, 2)
            op(ILOAD, 2); push(0); branch(IF_ICMPLT, "hide")
            op(ILOAD, 3); push(0); branch(IF_ICMPLT, "hide")
            op(WORLDMAP_GETDISPLAYPOSITION); op(ISTORE, 5); op(ISTORE, 4)
            op(WORLDMAP_GETSIZE); op(ISTORE, 7); op(ISTORE, 6)
            op(ILOAD, 6); push(0); branch(IF_ICMPLE, "hide")
            op(ILOAD, 7); push(0); branch(IF_ICMPLE, "hide")
            widget(IF_GETWIDTH, UID); op(ISTORE, 8)
            widget(IF_GETHEIGHT, UID); op(ISTORE, 9)
            project(2, 4, 8, 6)
            project(5, 3, 9, 7)
            push(0, 0); op(CC_SETPOSITION)
            push(0); op(CC_SETHIDE); op(RETURN)
            label("hide"); push(1); op(CC_SETHIDE)
        }),
    )

    private fun Script.project(a: Int, b: Int, pixels: Int, tiles: Int) {
        op(ILOAD, a); op(ILOAD, b); op(SUB)
        op(ILOAD, pixels); op(MULTIPLY); op(ILOAD, tiles); op(DIV)
        op(ILOAD, pixels); push(2); op(DIV); op(ADD); push(RADIUS); op(SUB)
    }

    private fun diamond(fill: Int): ByteArray {
        val image = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val distance = abs(x - RADIUS) + abs(y - RADIUS)
            if (distance <= RADIUS) image.setRGB(x, y, if (distance == RADIUS) 0xff3b2514.toInt() else fill)
        }
        return Sprites.encode(image)
    }
}
