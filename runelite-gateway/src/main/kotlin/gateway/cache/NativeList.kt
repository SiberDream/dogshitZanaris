package gateway.cache

import com.google.gson.JsonObject
import gateway.cache.Op.*

/** The declaration for a native row list and its templates. The row data stays per session. */
internal class NativeList(val group: Int, val declaration: JsonObject, val widgets: Map<Int, JsonObject>) {
    val view = declaration.number("viewComponent")
    val bar = declaration.number("scrollbarComponent", -1)
    val slotCount = declaration.number("slotCount")
    val rowHeight = declaration.number("rowHeight")
    val icon = declaration.number("iconStart")
    val label = declaration.number("labelStart", icon)
    val background = declaration.number("backgroundStart")
    val select = declaration.getAsJsonObject("select")
    val cards = declaration.getAsJsonObject("cards")
    val columns = declaration.number("columns", 1)
    val actions = widgets.getValue(label).getAsJsonArray("actions")?.map { it.asString }.orEmpty()
    val textColumns = declaration.getAsJsonArray("textColumns")?.map { it.asJsonObject }.orEmpty()
    val controls = declaration.getAsJsonArray("rowActions")?.map { it.asJsonObject }.orEmpty()
    val parts = cards?.getAsJsonArray("parts")?.map { it.asJsonObject }.orEmpty()
    val groupParts = cards?.getAsJsonArray("groupParts")?.map { it.asJsonObject }.orEmpty()
    val pools = (listOf(icon, label, background, declaration.number("detailStart", -1)) +
        (textColumns + controls + parts + groupParts).map { it.number("start") } +
        declaration.getAsJsonArray("rowParts")?.map { it.asInt }.orEmpty() +
        declaration.getAsJsonObject("rowChrome")?.entrySet()?.filter { it.key.endsWith("Start") }?.map { it.value.asInt }.orEmpty())
        .filter { it >= 0 }.flatMap { (it until it + slotCount).toList() }.toSet()

    companion object {
        const val CLEAR = 30012
        const val BACKGROUND = 30013
        const val TEXT = 30014
        const val ROW_OPERATIONS = 4
        const val ICON = 30015
        private const val CLICK = 30016
        const val RESET_SCROLL = 30017
        const val VIEWPORT_INIT = 30018
        private const val VIEWPORT_TICK = 30019
        const val NPC = 30020
        internal const val ROW_COLOUR = 30039
        const val RESTORE_SCROLL = 30040
        private const val UPDATE_SCROLLBAR = 72

        fun scripts(): List<NewGroup> {
            val scripts = mapOf(
                CLEAR to script(ints = 1, intArgs = 1) {
                    op(ILOAD, 0); op(CC_DELETEALL)
                },
                // view, child, x, y, width, height, width mode, colour, opacity, filled, hover colour (-1 disables)
                BACKGROUND to script(ints = 11, intArgs = 11) {
                    create(3)
                    dimensions()
                    op(ILOAD, 7); op(CC_SETCOLOUR)
                    op(ILOAD, 9); op(CC_SETFILL)
                    op(ILOAD, 8); op(CC_SETTRANS)
                    op(ILOAD, 10); push(-1); branch(IF_ICMPEQ, "done")
                    push(ROW_COLOUR); op(ILOAD, 0); op(ILOAD, 1); op(ILOAD, 10); push("iii"); op(CC_SETONMOUSEOVER)
                    push(ROW_COLOUR); op(ILOAD, 0); op(ILOAD, 1); op(ILOAD, 7); push("iii"); op(CC_SETONMOUSELEAVE)
                    label("done")
                },
                ROW_COLOUR to script(ints = 3, intArgs = 3) {
                    op(ILOAD, 0); op(ILOAD, 1); op(CC_FIND); push(0); branch(IF_ICMPEQ, "done")
                    op(ILOAD, 2); op(CC_SETCOLOUR)
                    label("done")
                },
                // view, child, x, y, width, height, width mode, font, colour, y-align, shadow, x-align, line height,
                // text, menu target, action packet prefix, four operation names
                TEXT to script(ints = 13, intArgs = 13, strings = 3 + ROW_OPERATIONS, stringArgs = 3 + ROW_OPERATIONS) {
                    create(4)
                    dimensions()
                    op(ILOAD, 7); op(CC_SETTEXTFONT)
                    op(ILOAD, 8); op(CC_SETCOLOUR)
                    op(ILOAD, 11); op(ILOAD, 9); op(ILOAD, 12); op(CC_SETTEXTALIGN)
                    op(ILOAD, 10); op(CC_SETTEXTSHADOW)
                    op(OLOAD, 0); op(CC_SETTEXT)
                    op(OLOAD, 2); op(STRING_LENGTH); push(0); branch(IF_ICMPEQ, "done")
                    op(OLOAD, 1); op(CC_SETOPBASE)
                    for (opId in 1..ROW_OPERATIONS) {
                        push(opId); op(OLOAD, opId + 2); op(CC_SETOP)
                    }
                    push(CLICK, Int.MIN_VALUE + 4); op(OLOAD, 2); push("is"); op(CC_SETONOP)
                    label("done")
                },
                // view, child, x, y, width, height, width mode, object id
                ICON to script(ints = 8, intArgs = 8) {
                    create(6)
                    dimensions()
                    op(ILOAD, 7); push(1); op(CC_SETOBJECT_NONUM)
                },
                CLICK to script(ints = 1, intArgs = 1, strings = 1, stringArgs = 1) {
                    op(OLOAD, 0); op(ILOAD, 0); op(APPEND_NUM); op(DOCHEAT)
                },
                RESET_SCROLL to script(ints = 1, intArgs = 1) {
                    push(0, 0); op(ILOAD, 0); op(IF_SETSCROLLPOS)
                },
                RESTORE_SCROLL to script(ints = 3, intArgs = 3) {
                    push(0); op(ILOAD, 2); op(ILOAD, 0); op(IF_SETSCROLLPOS)
                    op(ILOAD, 1); push(-1); branch(IF_ICMPEQ, "done")
                    op(ILOAD, 1); op(IF_GETHEIGHT); push(32); branch(IF_ICMPLE, "done")
                    op(ILOAD, 1); op(ILOAD, 0); op(ILOAD, 0); op(IF_GETSCROLLY); op(INVOKE, UPDATE_SCROLLBAR)
                    label("done")
                },
                // Store the last viewport report in a hidden widget. Most windows report a row
                // bucket; windows that keep their position report exact pixels for reopening.
                VIEWPORT_INIT to script(ints = 3, intArgs = 3, strings = 1, stringArgs = 1) {
                    push(VIEWPORT_TICK); op(ILOAD, 0); op(ILOAD, 1); op(ILOAD, 2); op(OLOAD, 0)
                    push("iiis"); op(ILOAD, 0); op(IF_SETONTIMER)
                },
                VIEWPORT_TICK to script(ints = 3, intArgs = 3, strings = 2, stringArgs = 1) {
                    push(""); op(ILOAD, 0); op(IF_GETWIDTH); op(APPEND_NUM); push(":"); op(APPEND)
                    op(ILOAD, 0); op(IF_GETHEIGHT); op(APPEND_NUM); push(":"); op(APPEND)
                    op(ILOAD, 0); op(IF_GETSCROLLY); op(ILOAD, 2); op(DIV); op(APPEND_NUM); op(OSTORE, 1)
                    op(ILOAD, 1); op(IF_GETTEXT); op(OLOAD, 1); op(COMPARE); push(0); branch(IF_ICMPEQ, "done")
                    op(OLOAD, 1); op(ILOAD, 1); op(IF_SETTEXT)
                    op(OLOAD, 0); op(OLOAD, 1); op(APPEND); op(DOCHEAT)
                    label("done")
                },
                // view, child, x, y, width, height, width mode, NPC, animation, pitch, yaw, zoom, body, offset X/Y, ortho
                NPC to script(ints = 16, intArgs = 16) {
                    create(6)
                    dimensions()
                    op(ILOAD, 12); push(0); branch(IF_ICMPEQ, "head")
                    op(ILOAD, 7); op(CC_SETNPCMODEL); branch(JUMP, "model")
                    label("head"); op(ILOAD, 7); op(CC_SETNPCHEAD)
                    label("model")
                    op(ILOAD, 8); op(CC_SETMODELANIM)
                    op(ILOAD, 13); op(ILOAD, 14); op(ILOAD, 9); op(ILOAD, 10); push(0); op(ILOAD, 11); op(CC_SETMODELANGLE)
                    op(ILOAD, 15); op(CC_SETMODELORTHOG)
                },
            )
            return scripts.map { (id, bytes) -> NewGroup(12, id, "tsps_rows_$id", bytes) }
        }

        private fun Script.create(type: Int) {
            op(ILOAD, 0); push(type); op(ILOAD, 1); push(0); op(CC_CREATE)
        }

        private fun Script.dimensions() {
            op(ILOAD, 2); op(ILOAD, 3); push(0, 0); op(CC_SETPOSITION)
            op(ILOAD, 4); op(ILOAD, 5); op(ILOAD, 6); push(0); op(CC_SETSIZE)
        }
    }
}
