package gateway.cache

import com.google.gson.JsonObject
import gateway.cache.Op.*

/** An inline native text box. The gateway receives its query on the existing connection. */
internal class NativeSearch(val group: Int, val declaration: JsonObject, val query: Int, val focusState: Int,
                            normalColor: Int, private val blurOnClick: List<Int>,
                            private val visibilityComponents: List<Int>) {
    val input = declaration.number("inputComponent")
    val background = declaration.number("backgroundComponent")
    val limit = declaration.number("maxLength", 60)
    val data = listOfNotNull(declaration.get("dataComponent")?.asInt) +
        declaration.getAsJsonArray("extraDataComponents")?.map { it.asInt }.orEmpty()
    val socket = declaration.getAsJsonObject("socket")
    val init = 31000 + (group - 30000) * 4
    val display = init + 1
    val focus = init + 2
    private val key = init + 3
    private val focusedColor = declaration.number("focusColor", normalColor)
    private val blurredColor = declaration.number("blurColor", normalColor)
    private fun uid(component: Int) = (group shl 16) or component
    private fun Script.component(opcode: Op, component: Int) = widget(opcode, uid(component))

    fun scripts(): List<NewGroup> {
        val (prefix, suffix) = declaration.string("textTemplate").ifEmpty { "%s" }.split("%s", limit = 2)
        val caret = declaration.string("caret")
        val scripts = mapOf(
            init to script {
                for (component in listOf(background, input)) {
                    push(focus, 1); push("i"); component(IF_SETONCLICK, component)
                }
                for (component in blurOnClick) {
                    push(focus, 0); push("i"); component(IF_SETONCLICK, component)
                }
                push(key, Int.MIN_VALUE + 8, Int.MIN_VALUE + 9); push("ii"); component(IF_SETONKEY, 0)
                if (declaration.get("focusOnOpen")?.asBoolean != false) {
                    push(1); op(INVOKE, focus)
                }
                else {
                    push(0); op(INVOKE, focus)
                }
            },
            focus to script(ints = 1, intArgs = 1) {
                op(ILOAD, 0); push(0); branch(IF_ICMPEQ, "release")
                for (component in visibilityComponents) {
                    component(IF_GETHIDE, component); push(1); branch(IF_ICMPEQ, "hidden")
                }
                push(0); op(INVOKE, CHAT_KEY_LISTENER)
                branch(JUMP, "state")
                label("hidden"); push(0); op(ISTORE, 0)
                label("release")
                component(IF_GETTEXT, focusState); push("1"); op(COMPARE); push(0); branch(IF_ICMPNE, "state")
                push(1); op(INVOKE, CHAT_KEY_LISTENER)
                label("state")
                push(""); op(ILOAD, 0); op(APPEND_NUM); component(IF_SETTEXT, focusState)
                op(ILOAD, 0); push(0); branch(IF_ICMPEQ, "blur")
                push(focusedColor); branch(JUMP, "apply")
                label("blur"); push(blurredColor)
                label("apply"); component(IF_SETCOLOUR, background)
                op(INVOKE, display)
            },
            display to script {
                component(IF_GETTEXT, query); op(STRING_LENGTH); push(0); branch(IF_ICMPGT, "query")
                component(IF_GETTEXT, focusState); push("1"); op(COMPARE); push(0); branch(IF_ICMPEQ, "emptyFocused")
                push(declaration.string("placeholder")); branch(JUMP, "draw")
                label("emptyFocused"); push(caret); branch(JUMP, "draw")
                label("query")
                push(prefix); component(IF_GETTEXT, query); op(ESCAPE_TEXT); op(APPEND); push(suffix); op(APPEND)
                component(IF_GETTEXT, focusState); push("1"); op(COMPARE); push(0); branch(IF_ICMPNE, "draw")
                push(caret); op(APPEND)
                label("draw"); component(IF_SETTEXT, input)
            },
            key to script(ints = 3, intArgs = 2, strings = 1) {
                op(ILOAD, 0); push(13); branch(IF_ICMPEQ, "close")
                for (component in visibilityComponents) {
                    component(IF_GETHIDE, component); push(1); branch(IF_ICMPEQ, "release")
                }
                component(IF_GETTEXT, focusState); push("1"); op(COMPARE); push(0); branch(IF_ICMPNE, "done")
                component(IF_GETTEXT, query); op(OSTORE, 0)
                op(OLOAD, 0); op(STRING_LENGTH); op(ISTORE, 2)
                op(ILOAD, 0); push(85); branch(IF_ICMPEQ, "backspace")
                op(ILOAD, 2); push(limit); branch(IF_ICMPGE, "done")
                op(ILOAD, 1); push(32); branch(IF_ICMPLT, "done")
                op(ILOAD, 1); push(126); branch(IF_ICMPGT, "done")
                op(OLOAD, 0); op(ILOAD, 1); op(APPEND_CHAR); branch(JUMP, "change")
                label("backspace")
                op(ILOAD, 2); push(0); branch(IF_ICMPEQ, "done")
                op(OLOAD, 0); push(0); op(ILOAD, 2); push(1); op(SUB); op(SUBSTRING)
                label("change")
                component(IF_SETTEXT, query); op(INVOKE, display)
                push("$NATIVE_WINDOW_PREFIX$group:q:"); component(IF_GETTEXT, query); op(APPEND)
                push(":"); op(APPEND); op(DOCHEAT)
                op(RETURN)
                label("release"); push(0); op(INVOKE, focus); op(RETURN)
                label("close"); op(IF_CLOSE)
                label("done")
            },
        )
        return scripts.map { (id, bytes) -> NewGroup(12, id, "tsps_search_$id", bytes) }
    }

}

internal const val NATIVE_WINDOW_PREFIX = "tsps-native-window:"
// The same listener toggle used by stock Settings search. RuneLite checks the listener before
// remapping letters and numbers. Toggling it directly avoids dismissing chatbox prompts.
internal const val CHAT_KEY_LISTENER = 927
