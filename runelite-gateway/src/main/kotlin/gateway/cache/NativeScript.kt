package gateway.cache

import java.io.DataOutputStream
import java.nio.ByteBuffer
import gateway.cache.Op.ICONST
import gateway.cache.Op.RETURN
import gateway.cache.Op.SCONST

internal fun script(ints: Int = 0, intArgs: Int = 0, strings: Int = 0, stringArgs: Int = 0, body: Script.() -> Unit): ByteArray =
    Script().apply(body).encode(ints, intArgs, strings, stringArgs)

internal enum class Op(val id: Int) {
    ICONST(0), GET_VARP(1), SCONST(3), JUMP(6), IF_ICMPNE(7), IF_ICMPEQ(8), IF_ICMPLT(9), IF_ICMPGT(10),
    RETURN(21), GET_VARBIT(25), IF_ICMPLE(31), IF_ICMPGE(32), ILOAD(33), ISTORE(34), OLOAD(35), OSTORE(36), INVOKE(40), GET_VARC_INT(42), SET_VARC_INT(43),
    CC_CREATE(100), CC_DELETEALL(102), CC_FIND(200), CC_SETPOSITION(1000), CC_SETSIZE(1001), CC_SETHIDE(1003), CC_SETCOLOUR(1101),
    CC_SETFILL(1102), CC_SETTRANS(1103), CC_SETGRAPHIC(1105), CC_SET2DANGLE(1106), CC_SETTEXT(1112), CC_SETTEXTFONT(1113),
    CC_SETTEXTALIGN(1114), CC_SETTEXTSHADOW(1115),
    CC_SETMODELANGLE(1109), CC_SETMODELANIM(1110), CC_SETMODELORTHOG(1111), CC_SETNPCHEAD(1201), CC_SETOBJECT_NONUM(1205), CC_SETNPCMODEL(1215),
    CC_SETOP(1300), CC_SETOPBASE(1305), CC_SETONMOUSEOVER(1403), CC_SETONMOUSELEAVE(1404), CC_SETONVARTRANSMIT(1407), CC_SETONOP(1409), CC_GETOPBASE(1802),
    IF_SETPOSITION(2000), IF_SETSIZE(2001), IF_SETHIDE(2003), IF_SETSCROLLPOS(2100), IF_SETCOLOUR(2101), IF_SETTEXT(2112), IF_SETSCROLLSIZE(2120),
    IF_SETMODELANGLE(2109), IF_SETMODELORTHOG(2111),
    IF_SETNPCMODEL(2215), IF_SETOP(2300), IF_SETOPBASE(2305), IF_CLEAROPS(2307),
    IF_SETONCLICK(2400), IF_SETONMOUSEOVER(2403), IF_SETONMOUSELEAVE(2404), IF_SETONTIMER(2408), IF_SETONSCROLLWHEEL(2417), IF_SETONKEY(2419), IF_SETONRESIZE(2427),
    IF_GETWIDTH(2502), IF_GETHEIGHT(2503), IF_GETHIDE(2504), IF_GETSCROLLY(2601), IF_GETTEXT(2602), IF_GETCOLOUR(2611), IF_GETOPBASE(2802),
    IF_CLOSE(3103), SETKEYINPUTMODE_ALL(3138), COORD(3308), COORDX(3309), COORDZ(3310), COORDY(3311), KEYHELD(3500),
    ENUM_GETOUTPUTCOUNT(3411), STRUCT_PARAM(6516),
    ADD(4000), SUB(4001), MULTIPLY(4002), DIV(4003), TESTBIT(4010), MOD(4011), MIN(4016), MAX(4017),
    SIN(4032), COS(4033), ATAN2(4034),
    APPEND_NUM(4100), APPEND(4101), LOWERCASE(4103),
    COMPARE(4107), PARAHEIGHT(4108), ESCAPE_TEXT(4111), APPEND_CHAR(4112), STRING_LENGTH(4117), SUBSTRING(4118), STRING_INDEXOF_STRING(4121),
    SAFEPARSEINT(4127), DOCHEAT(5020), CAM_GETANGLE_YA(5506),
    WORLDMAP_ISLOADED(6605), WORLDMAP_JUMPTOSOURCECOORD_INSTANT(6609), WORLDMAP_GETDISPLAYPOSITION(6610),
    WORLDMAP_GETDISPLAYCOORD(6617), WORLDMAP_GETSIZE(6622), MINIMAP_GETZOOM(7253),
}

/** Label offsets are relative to the instruction following the jump. */
internal class Script {
    private data class Instruction(val op: Op, val operand: Int, val text: String? = null, val target: String? = null)
    private val instructions = mutableListOf<Instruction>()
    private val labels = mutableMapOf<String, Int>()

    fun op(op: Op, operand: Int = 0) { instructions += Instruction(op, operand) }
    fun push(vararg ints: Int) { ints.forEach { op(ICONST, it) } }
    fun push(text: String) { instructions += Instruction(SCONST, 0, text = text) }
    fun widget(op: Op, component: Int) { push(component); op(op) }
    fun branch(op: Op, target: String) { instructions += Instruction(op, 0, target = target) }
    fun label(name: String) { check(labels.put(name, instructions.size) == null) }

    private fun DataOutputStream.writeInstructions() {
        instructions.forEachIndexed { index, instruction ->
            writeShort(instruction.op.id)
            val offset = instruction.target?.let { labels.getValue(it) - index - 1 } ?: instruction.operand
            when {
                instruction.text != null -> cacheString(instruction.text)
                instruction.op.id >= 100 || instruction.op == RETURN -> writeByte(offset)
                else -> writeInt(offset)
            }
        }
    }

    /** Add a prelude to a cache script without changing the original relative branches or switches. */
    fun prependTo(original: ByteArray): ByteArray {
        val input = ByteBuffer.wrap(original)
        require(input.get(0).toInt() == 0) { "expected an unnamed clientscript" }
        val switchLength = input.getShort(original.size - 2).toInt() and 0xffff
        val footer = original.size - 2 - switchLength - 16
        val prefix = cacheBytes { writeInstructions() }
        val result = original.copyOfRange(0, 1) + prefix + original.copyOfRange(1, original.size)
        ByteBuffer.wrap(result).putInt(footer + prefix.size, input.getInt(footer) + instructions.size)
        return result
    }

    fun encode(ints: Int, intArgs: Int, strings: Int, stringArgs: Int): ByteArray = cacheBytes {
        op(RETURN)
        writeByte(0) // null script name
        writeInstructions()
        writeInt(instructions.size)
        writeShort(ints)
        writeShort(strings)
        writeShort(0) // long locals
        writeShort(intArgs)
        writeShort(stringArgs)
        writeShort(0) // long arguments
        writeByte(0) // switch tables
        writeShort(1) // switch section length
    }
}
