package gateway.cache

import com.google.gson.JsonObject
import gateway.cache.CommandsWindow.DATA
import gateway.cache.CommandsWindow.FOCUS
import gateway.cache.CommandsWindow.INIT
import gateway.cache.CommandsWindow.INPUT
import gateway.cache.CommandsWindow.KEY
import gateway.cache.CommandsWindow.LABEL
import gateway.cache.CommandsWindow.LIST
import gateway.cache.CommandsWindow.QUERY
import gateway.cache.CommandsWindow.RENDER
import gateway.cache.CommandsWindow.SCROLL
import gateway.cache.CommandsWindow.SCROLLBAR
import gateway.cache.CommandsWindow.SEARCH_BOX
import gateway.cache.CommandsWindow.STATUS
import gateway.cache.CommandsWindow.uid
import gateway.cache.Op.*

/** Original CS2 for the commands modal. Queries and matching stay in the client. */
internal object CommandsScripts {
    private const val KEY_CODE = Int.MIN_VALUE + 8
    private const val KEY_CHAR = Int.MIN_VALUE + 9
    private const val ESCAPE_KEY = 13
    private const val BACKSPACE_KEY = 85
    private const val BUILD_SCROLLBAR = 30
    private const val UPDATE_SCROLLBAR = 72

    fun build(search: JsonObject, list: JsonObject, status: JsonObject, row: JsonObject): Map<Int, ByteArray> {
        val focusColor = search.number("focusColor")
        val blurColor = search.number("blurColor")
        val rowHeight = list.number("rowHeight")
        val (matchPrefix, matchSuffix) = status.string("matches").split("%total", limit = 2)
        val (labelPrefix, labelSuffix) = search.string("textTemplate").split("%s", limit = 2)
        return mapOf(
            INIT to script {
                push(KEY, KEY_CODE, KEY_CHAR); push("ii"); commandWidget(IF_SETONKEY, INPUT)
                for (component in listOf(SEARCH_BOX, INPUT, STATUS, LIST, SCROLLBAR)) {
                    push(FOCUS, if (component == SEARCH_BOX || component == INPUT) 1 else 0)
                    push("i"); commandWidget(IF_SETONCLICK, component)
                }
            },
            FOCUS to script(ints = 1, intArgs = 1) {
                op(ILOAD, 0); push(0); branch(IF_ICMPEQ, "blur")
                push(0); op(INVOKE, CHAT_KEY_LISTENER)
                push(focusColor); branch(JUMP, "apply")
                label("blur")
                commandWidget(IF_GETCOLOUR, SEARCH_BOX); push(focusColor); branch(IF_ICMPNE, "blurred")
                push(1); op(INVOKE, CHAT_KEY_LISTENER)
                label("blurred"); push(blurColor)
                label("apply"); commandWidget(IF_SETCOLOUR, SEARCH_BOX); op(INVOKE, LABEL)
            },
            KEY to script(ints = 3, intArgs = 2, strings = 1) {
                val code = 0
                val char = 1
                val length = 2
                op(ILOAD, code); push(ESCAPE_KEY); branch(IF_ICMPEQ, "close")
                commandWidget(IF_GETCOLOUR, SEARCH_BOX); push(focusColor); branch(IF_ICMPNE, "done")
                commandWidget(IF_GETTEXT, QUERY); op(OSTORE, 0)
                op(OLOAD, 0); op(STRING_LENGTH); op(ISTORE, length)
                op(ILOAD, code); push(BACKSPACE_KEY); branch(IF_ICMPEQ, "backspace")
                op(ILOAD, length); push(search.number("maxLength")); branch(IF_ICMPGE, "done")
                op(ILOAD, char); push(32); branch(IF_ICMPLT, "done")
                op(ILOAD, char); push(126); branch(IF_ICMPGT, "done")
                op(OLOAD, 0); op(ILOAD, char); op(APPEND_CHAR); branch(JUMP, "apply")
                label("backspace")
                op(ILOAD, length); push(0); branch(IF_ICMPEQ, "done")
                op(OLOAD, 0); push(0); op(ILOAD, length); push(1); op(SUB); op(SUBSTRING)
                label("apply")
                commandWidget(IF_SETTEXT, QUERY); op(INVOKE, RENDER); op(RETURN)
                label("close"); op(IF_CLOSE)
                label("done")
            },
            LABEL to script {
                commandWidget(IF_GETCOLOUR, SEARCH_BOX); push(focusColor); branch(IF_ICMPEQ, "focused")
                commandWidget(IF_GETTEXT, QUERY); op(STRING_LENGTH); push(0); branch(IF_ICMPGT, "filled")
                push(search.string("placeholder")); branch(JUMP, "draw")
                label("filled"); push(labelPrefix); commandWidget(IF_GETTEXT, QUERY); op(ESCAPE_TEXT); op(APPEND)
                push(labelSuffix); op(APPEND); branch(JUMP, "draw")
                label("focused")
                commandWidget(IF_GETTEXT, QUERY); op(STRING_LENGTH); push(0); branch(IF_ICMPGT, "focusedText")
                push(search.string("caret")); branch(JUMP, "draw")
                label("focusedText"); push(labelPrefix); commandWidget(IF_GETTEXT, QUERY); op(ESCAPE_TEXT); op(APPEND)
                push(labelSuffix + search.string("caret")); op(APPEND)
                label("draw"); commandWidget(IF_SETTEXT, INPUT)
            },
            RENDER to script(ints = 5, strings = 3) {
                val begin = 0
                val end = 1
                val count = 2
                val dataLength = 3
                val contentHeight = 4
                val data = 0
                val term = 1
                val name = 2

                op(INVOKE, LABEL)
                commandWidget(CC_DELETEALL, LIST)
                commandWidget(IF_GETTEXT, DATA); op(OSTORE, data)
                op(OLOAD, data); op(STRING_LENGTH); op(ISTORE, dataLength)
                commandWidget(IF_GETTEXT, QUERY); op(LOWERCASE); op(OSTORE, term)
                trim(term, begin, end)
                push(0); op(ISTORE, begin)

                label("nextRow")
                op(ILOAD, begin); op(ILOAD, dataLength); branch(IF_ICMPGE, "finish")
                op(OLOAD, data); push("\n"); op(ILOAD, begin); op(STRING_INDEXOF_STRING); op(ISTORE, end)
                op(ILOAD, end); push(0); branch(IF_ICMPLT, "finish")
                op(OLOAD, data); op(ILOAD, begin); op(ILOAD, end); op(SUBSTRING); op(OSTORE, name)
                op(ILOAD, end); push(1); op(ADD); op(ISTORE, begin)
                op(OLOAD, name); op(LOWERCASE); op(OLOAD, term); push(0); op(STRING_INDEXOF_STRING)
                push(0); branch(IF_ICMPLT, "nextRow")

                push(uid(LIST), 4); op(ILOAD, count); push(0); op(CC_CREATE)
                push(row.number("rawX")); op(ILOAD, count); push(rowHeight); op(MULTIPLY); push(0, 0); op(CC_SETPOSITION)
                push(0, rowHeight, 1, 0); op(CC_SETSIZE)
                push(row.number("fontId")); op(CC_SETTEXTFONT)
                push(row.number("xTextAlignment"), row.number("yTextAlignment"), row.number("lineHeight")); op(CC_SETTEXTALIGN)
                push(if (row.flag("textShadowed")) 1 else 0); op(CC_SETTEXTSHADOW)
                push(row.number("textColor")); op(CC_SETCOLOUR)
                op(OLOAD, name); op(ESCAPE_TEXT); op(CC_SETTEXT)
                op(ILOAD, count); push(1); op(ADD); op(ISTORE, count)
                branch(JUMP, "nextRow")

                label("finish")
                op(ILOAD, count); push(rowHeight); op(MULTIPLY); op(ISTORE, contentHeight)
                push(SCROLL); op(ILOAD, contentHeight); push("i"); commandWidget(IF_SETONRESIZE, LIST)
                push(0, 0); commandWidget(IF_SETSCROLLPOS, LIST)
                op(ILOAD, contentHeight); op(INVOKE, SCROLL)
                op(ILOAD, count); push(0); branch(IF_ICMPEQ, "empty")
                push(matchPrefix); op(ILOAD, count); op(APPEND_NUM); push(matchSuffix); op(APPEND)
                branch(JUMP, "status")
                label("empty"); push(status.string("empty"))
                label("status"); commandWidget(IF_SETTEXT, STATUS)
            },
            SCROLL to script(ints = 1, intArgs = 1) {
                push(0); op(ILOAD, 0); commandWidget(IF_GETHEIGHT, LIST); op(MAX); commandWidget(IF_SETSCROLLSIZE, LIST)
                // The stock vertical scrollbar needs room for its two 16-pixel arrows.
                commandWidget(IF_GETHEIGHT, LIST); push(32); branch(IF_ICMPLE, "hide")
                push(0); commandWidget(IF_SETHIDE, SCROLLBAR)
                push(uid(SCROLLBAR), uid(LIST)); op(INVOKE, BUILD_SCROLLBAR)
                push(uid(SCROLLBAR), uid(LIST)); commandWidget(IF_GETSCROLLY, LIST); op(INVOKE, UPDATE_SCROLLBAR)
                op(RETURN)
                label("hide")
                push(1); commandWidget(IF_SETHIDE, SCROLLBAR)
                push(-1); push(""); commandWidget(IF_SETONSCROLLWHEEL, LIST)
                push(0, 0); commandWidget(IF_SETSCROLLPOS, LIST)
            },
        )
    }

    /** Search input accepts printable ASCII, so trim the space at either end. */
    private fun Script.trim(term: Int, begin: Int, end: Int) {
        push(0); op(ISTORE, begin)
        op(OLOAD, term); op(STRING_LENGTH); op(ISTORE, end)
        label("trimLeft")
        op(ILOAD, begin); op(ILOAD, end); branch(IF_ICMPGE, "trimDone")
        op(OLOAD, term); op(ILOAD, begin); op(ILOAD, begin); push(1); op(ADD); op(SUBSTRING)
        push(" "); op(COMPARE); push(0); branch(IF_ICMPNE, "trimRight")
        op(ILOAD, begin); push(1); op(ADD); op(ISTORE, begin)
        branch(JUMP, "trimLeft")
        label("trimRight")
        op(ILOAD, begin); op(ILOAD, end); branch(IF_ICMPGE, "trimDone")
        op(OLOAD, term); op(ILOAD, end); push(1); op(SUB); op(ILOAD, end); op(SUBSTRING)
        push(" "); op(COMPARE); push(0); branch(IF_ICMPNE, "trimDone")
        op(ILOAD, end); push(1); op(SUB); op(ISTORE, end)
        branch(JUMP, "trimRight")
        label("trimDone")
        op(OLOAD, term); op(ILOAD, begin); op(ILOAD, end); op(SUBSTRING); op(OSTORE, term)
    }

    private fun Script.commandWidget(op: Op, component: Int) = widget(op, uid(component))
}
