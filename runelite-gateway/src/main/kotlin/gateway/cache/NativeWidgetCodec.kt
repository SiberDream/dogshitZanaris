package gateway.cache

import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Revision 243 IF3 cache components. Server-authored actions keep their component identities. */
internal object NativeWidgetCodec {
    /**
     * Revision 243's sub-interface open listener walks every slot up to the last
     * file ID. Use inert widgets for skipped IDs without renumbering real buttons.
     */
    fun fillGaps(files: Map<Int, ByteArray>): Map<Int, ByteArray> {
        val blank = encode(JsonObject().apply {
            addProperty("type", 0)
            addProperty("parentUid", -1)
            addProperty("isHidden", true)
        })
        return (0..files.keys.max()).associateWith { files[it] ?: blank }
    }

    fun encode(widget: JsonObject, allowActions: Boolean = true, useScrollSize: Boolean = true,
               hoverListener: List<Int> = emptyList()): ByteArray = cacheBytes {
        val type = widget.number("type")
        writeByte(-1)
        writeByte(type)
        writeShort(widget.number("contentType"))
        for (field in listOf("rawX", "rawY", "rawWidth", "rawHeight")) writeShort(widget.number(field))
        for (field in listOf("widthMode", "heightMode", "xPositionMode", "yPositionMode")) writeByte(widget.number(field))
        writeShort(widget.number("parentUid"))
        writeBoolean(widget.flag("isHidden") || widget.flag("hidden"))
        when (type) {
            0 -> {
                writeShort(if (useScrollSize) widget.number("scrollWidth") else 0)
                writeShort(if (useScrollSize) widget.number("scrollHeight") else 0)
                writeBoolean(widget.flag("noClickThrough"))
            }
            3 -> {
                writeInt(widget.number("color"))
                writeBoolean(widget.flag("filled"))
                writeByte(widget.number("opacity"))
            }
            4 -> {
                writeShort(widget.number("fontId", -1))
                cacheString(widget.string("text"))
                for (field in listOf("lineHeight", "xTextAlignment", "yTextAlignment")) writeByte(widget.number(field))
                writeBoolean(widget.flag("textShadowed"))
                writeInt(widget.number("textColor"))
            }
            5 -> {
                writeInt(widget.number("spriteId", -1))
                writeShort(widget.number("spriteAngle"))
                writeBoolean(widget.flag("spriteTiling"))
                writeByte(widget.number("opacity"))
                writeByte(widget.number("borderType"))
                writeInt(widget.number("graphicShadow"))
                writeBoolean(widget.flag("flippedV"))
                writeBoolean(widget.flag("flippedH"))
            }
            6 -> {
                writeInt(widget.number("modelId", -1))
                for (field in listOf("modelOffsetX", "modelOffsetY", "rotationX", "rotationY", "rotationZ", "modelZoom")) {
                    writeShort(widget.number(field))
                }
                writeShort(widget.number("sequenceId", -1))
                writeBoolean(widget.flag("modelOrthog"))
                writeShort(0)
                if (widget.number("widthMode") != 0) writeShort(0)
                if (widget.number("heightMode") != 0) writeShort(0)
            }
            9 -> {
                writeByte(widget.number("lineWidth", 1))
                writeInt(widget.number("color"))
                writeBoolean(widget.flag("lineDirection"))
            }
            else -> error("Unsupported native widget type $type")
        }
        val flags = if (allowActions) widget.number("flags") else 0
        writeByte(flags ushr 16); writeShort(flags)
        cacheString(widget.string("dataText"))
        val actions = widget.getAsJsonArray("actions").takeIf { allowActions }
        writeByte(actions?.size() ?: 0)
        actions?.forEach { cacheString(if (it.isJsonNull) "" else it.asString) }
        writeByte(widget.number("dragZoneSize"))
        writeByte(widget.number("dragThreshold"))
        writeBoolean(widget.flag("isScrollBar"))
        cacheString(widget.string("spellActionName"))
        for (name in listOf("onLoad", "onMouseOver", "onMouseLeave", "onTargetLeave", "onTargetEnter",
            "onVarTransmit", "onInvTransmit", "onStatTransmit", "onTimer", "onOp", "onMouseRepeat", "onClick",
            "onClickRepeat", "onRelease", "onHold", "onDrag", "onDragComplete", "onScroll")) {
            if (name == "onMouseOver" && hoverListener.isNotEmpty()) {
                writeByte(hoverListener.size)
                for (arg in hoverListener) {
                    writeByte(0)
                    writeInt(arg)
                }
                continue
            }
            val listener = widget.getAsJsonArray(name)
            writeByte(listener?.size() ?: 0)
            listener?.forEach {
                if (it.asJsonPrimitive.isString) {
                    writeByte(1)
                    cacheString(it.asString)
                } else {
                    writeByte(0)
                    writeInt(it.asInt)
                }
            }
        }
        for (name in listOf("varTransmitTriggers", "invTransmitTriggers", "statTransmitTriggers")) {
            val triggers = widget.getAsJsonArray(name)
            writeByte(triggers?.size() ?: 0)
            triggers?.forEach { writeInt(it.asInt) }
        }
    }
}

internal fun JsonObject.number(name: String, fallback: Int = 0) = get(name)?.takeUnless { it.isJsonNull }?.asInt ?: fallback
internal fun JsonObject.flag(name: String) = get(name)?.takeUnless { it.isJsonNull }?.asBoolean ?: false
internal fun JsonObject.string(name: String) = get(name)?.takeUnless { it.isJsonNull }?.asString.orEmpty()

internal fun cacheBytes(write: DataOutputStream.() -> Unit): ByteArray =
    ByteArrayOutputStream().also { DataOutputStream(it).use(write) }.toByteArray()

internal fun DataOutputStream.cacheString(text: String) {
    write(text.toByteArray(DbTypes.CP1252))
    writeByte(0)
}
