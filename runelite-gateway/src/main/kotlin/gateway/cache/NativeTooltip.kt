package gateway.cache

import com.google.gson.JsonObject
import gateway.cache.Op.*

/** One passive tooltip per window. The cursor can still reach rows behind it. */
internal object NativeTooltip {
    const val BIND_ROW = 30041
    const val BIND_STATUS = 30042
    const val HIDE = 30043
    private const val SHOW = 30044
    private const val ROW_ENTER = 30045
    private const val ROW_LEAVE = 30046
    private const val STATUS_ENTER = 30047
    private const val FONT = 494
    private const val LINE_HEIGHT = 13
    private const val PADDING = 7
    const val ALL = -2
    private const val STATUS = -1

    fun widgets(first: Int): Map<Int, ByteArray> {
        fun encode(type: Int, parent: Int, config: JsonObject.() -> Unit) = NativeWidgetCodec.encode(JsonObject().apply {
            addProperty("type", type)
            addProperty("parentUid", parent)
            config()
        })
        return mapOf(
            first to encode(0, 0) {
                addProperty("rawY", 12)
                addProperty("xPositionMode", 1)
                addProperty("yPositionMode", 2)
                addProperty("isHidden", true)
            },
            first + 1 to encode(3, first) {
                addProperty("widthMode", 1)
                addProperty("heightMode", 1)
                addProperty("color", 0x201a13)
                addProperty("filled", true)
            },
            first + 2 to encode(3, first) {
                addProperty("widthMode", 1)
                addProperty("heightMode", 1)
                addProperty("color", 0xc19b60)
            },
            first + 3 to encode(4, first) {
                addProperty("rawX", PADDING)
                addProperty("rawY", PADDING)
                addProperty("rawWidth", PADDING * 2)
                addProperty("rawHeight", PADDING * 2)
                addProperty("widthMode", 1)
                addProperty("heightMode", 1)
                addProperty("fontId", FONT)
                addProperty("lineHeight", LINE_HEIGHT)
                addProperty("textColor", 0xe8ded0)
                addProperty("textShadowed", true)
            },
        )
    }

    fun scripts(): List<NewGroup> = mapOf(
        // list uid, row background child, tooltip uid, resting colour, hover colour, body
        BIND_ROW to script(ints = 5, intArgs = 5, strings = 1, stringArgs = 1) {
            op(ILOAD, 0); op(ILOAD, 1); op(CC_FIND); push(0); branch(IF_ICMPEQ, "done")
            push(ROW_ENTER); op(ILOAD, 0); op(ILOAD, 1); op(ILOAD, 2); op(ILOAD, 4); op(OLOAD, 0)
            push("iiiis"); op(CC_SETONMOUSEOVER)
            push(ROW_LEAVE); op(ILOAD, 0); op(ILOAD, 1); op(ILOAD, 2); op(ILOAD, 3)
            push("iiii"); op(CC_SETONMOUSELEAVE)
            label("done")
        },
        ROW_ENTER to script(ints = 4, intArgs = 4, strings = 1, stringArgs = 1) {
            op(ILOAD, 3); push(-1); branch(IF_ICMPEQ, "tooltip")
            op(ILOAD, 0); op(ILOAD, 1); op(ILOAD, 3); op(INVOKE, NativeList.ROW_COLOUR)
            label("tooltip")
            op(ILOAD, 2); op(ILOAD, 1); op(OLOAD, 0); op(INVOKE, SHOW)
        },
        ROW_LEAVE to script(ints = 4, intArgs = 4) {
            op(ILOAD, 0); op(ILOAD, 1); op(ILOAD, 3); op(INVOKE, NativeList.ROW_COLOUR)
            op(ILOAD, 2); op(ILOAD, 1); op(INVOKE, HIDE)
        },
        // Status hover reads the note at event time, after the server packet has populated it.
        BIND_STATUS to script(ints = 3, intArgs = 3) {
            push(STATUS_ENTER); op(ILOAD, 1); op(ILOAD, 2); push("ii"); op(ILOAD, 0); op(IF_SETONMOUSEOVER)
            push(HIDE); op(ILOAD, 2); push(STATUS); push("ii"); op(ILOAD, 0); op(IF_SETONMOUSELEAVE)
        },
        STATUS_ENTER to script(ints = 2, intArgs = 2) {
            op(ILOAD, 1); push(STATUS); op(ILOAD, 0); op(IF_GETTEXT); op(INVOKE, SHOW)
        },
        // Tooltip uid, owner, text. Center the panel at the bottom of the modal.
        SHOW to script(ints = 5, intArgs = 2, strings = 1, stringArgs = 1) {
            op(OLOAD, 0); op(STRING_LENGTH); push(0); branch(IF_ICMPEQ, "done")
            op(ILOAD, 0); push(65536); op(DIV); push(65536); op(MULTIPLY); op(ISTORE, 2)
            op(ILOAD, 2); op(IF_GETWIDTH); push(PADDING * 4); op(SUB); push(420); op(MIN); push(PADDING * 2 + 1); op(MAX); op(ISTORE, 3)
            op(OLOAD, 0); op(ILOAD, 3); push(PADDING * 2); op(SUB); push(FONT); op(PARAHEIGHT)
            push(LINE_HEIGHT); op(MULTIPLY); push(PADDING * 2); op(ADD)
            op(ILOAD, 2); op(IF_GETHEIGHT); push(24); op(SUB); push(PADDING * 2); op(MAX); op(MIN); op(ISTORE, 4)
            op(ILOAD, 3); op(ILOAD, 4); push(0, 0); op(ILOAD, 0); op(IF_SETSIZE)
            op(OLOAD, 0); op(ILOAD, 0); push(3); op(ADD); op(IF_SETTEXT)
            push(""); op(ILOAD, 1); op(APPEND_NUM); op(ILOAD, 0); op(IF_SETOPBASE)
            push(0); op(ILOAD, 0); op(IF_SETHIDE)
            label("done")
        },
        HIDE to script(ints = 2, intArgs = 2) {
            op(ILOAD, 1); push(ALL); branch(IF_ICMPEQ, "hide")
            push(""); op(ILOAD, 1); op(APPEND_NUM); op(ILOAD, 0); op(IF_GETOPBASE)
            op(COMPARE); push(0); branch(IF_ICMPNE, "done")
            label("hide"); push(1); op(ILOAD, 0); op(IF_SETHIDE)
            label("done")
        },
    ).map { (id, bytes) -> NewGroup(12, id, "tsps_tooltip_$id", bytes) }
}
