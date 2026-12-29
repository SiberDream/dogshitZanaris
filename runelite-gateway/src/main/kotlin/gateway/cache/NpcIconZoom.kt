package gateway.cache

import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Fit cache NPC models into native list widgets, whose renderer draws at a fixed perspective. */
internal class NpcIconZoom(private val cache: Cache, private val types: NpcTypes) {
    private data class Bounds(val horizontal: Double, val vertical: Int)
    private data class Mesh(val coordinates: IntArray, val bounds: Bounds)
    private data class View(val npc: Int, val pitch: Int, val yaw: Int)
    private data class Silhouette(val left: Double, val top: Double, val right: Double, val bottom: Double)
    data class Camera(val zoom: Int, val offsetX: Int = 0, val offsetY: Int = 0, val orthographic: Boolean = false)

    private val models = ConcurrentHashMap<Int, Mesh>()
    private val silhouettes = ConcurrentHashMap<View, Silhouette>()

    fun preview(npc: Int, width: Int, height: Int, pitch: Int, yaw: Int, defaultZoom: Int): Camera {
        val silhouette = silhouettes.computeIfAbsent(View(npc, pitch, yaw), ::project)
        if (silhouette === UNKNOWN_SILHOUETTE) return Camera(fit(npc, true, width, height, defaultZoom))
        val padding = 12 // Six pixels per side keeps the idle pose clear of the title and details.
        val across = (silhouette.right - silhouette.left) / (width - padding).coerceAtLeast(1)
        val down = (silhouette.bottom - silhouette.top) / (height - padding).coerceAtLeast(1)
        val zoom = ceil(maxOf(across, down) * PROJECTION_SCALE).toInt().coerceIn(64, 0xffff)
        val centreX = (silhouette.left + silhouette.right) / 2
        val centreY = (silhouette.top + silhouette.bottom) / 2
        val pitchRadians = angle(pitch)
        // The native renderer adds the widget's Y offset to both the vertical and depth
        // translations before pitching. Undo that projection to centre the visible silhouette.
        val yResponse = cos(pitchRadians) - sin(pitchRadians)
        val offsetY = if (abs(yResponse) > 0.1) (-centreY / yResponse).roundToInt() else 0
        return Camera(zoom, (-centreX).roundToInt(), offsetY, orthographic = true)
    }

    private fun project(view: View): Silhouette {
        val type = types.body(view.npc)
        val meshes = type.models.map { models.computeIfAbsent(it, ::load) }
        if (meshes.isEmpty() || meshes.any { it.coordinates.isEmpty() }) return UNKNOWN_SILHOUETTE
        val sinYaw = sin(angle(view.yaw))
        val cosYaw = cos(angle(view.yaw))
        val sinPitch = sin(angle(view.pitch))
        val cosPitch = cos(angle(view.pitch))
        val widthScale = type.widthScale / 128.0
        val heightScale = type.heightScale / 128.0
        var left = Double.POSITIVE_INFINITY
        var top = Double.POSITIVE_INFINITY
        var right = Double.NEGATIVE_INFINITY
        var bottom = Double.NEGATIVE_INFINITY
        for (mesh in meshes) {
            val vertices = mesh.coordinates
            for (i in vertices.indices step 3) {
                val x = vertices[i] * widthScale
                val y = vertices[i + 1] * heightScale
                val z = vertices[i + 2] * widthScale
                val projectedX = z * sinYaw + x * cosYaw
                val projectedY = y * cosPitch - (z * cosYaw - x * sinYaw) * sinPitch
                left = minOf(left, projectedX)
                right = maxOf(right, projectedX)
                top = minOf(top, projectedY)
                bottom = maxOf(bottom, projectedY)
            }
        }
        return Silhouette(left, top, right, bottom)
    }

    private fun angle(value: Int) = value * Math.PI / 1024

    fun fit(npc: Int, fullBody: Boolean, width: Int, height: Int, defaultZoom: Int): Int {
        val type = types.body(npc)
        val ids = if (fullBody) type.models else type.headModels
        val bounds = ids.map { models.computeIfAbsent(it, ::load).bounds }
        val radius = bounds.maxOfOrNull {
            if (fullBody) hypot(it.horizontal * type.widthScale / 128, it.vertical * type.heightScale / 128.0)
            else hypot(it.horizontal, it.vertical.toDouble())
        } ?: UNKNOWN_RADIUS
        val halfBox = (minOf(width, height) / 2.0 - 6).coerceAtLeast(1.0)
        // The near side of the model can be one radius closer to the camera. Leave extra room
        // for idle animations and fit into the smaller axis so wide creatures fit short boxes.
        val required = ceil(radius * (1 + PROJECTION_SCALE / halfBox) * 1.25).toInt()
        return maxOf(defaultZoom, required).coerceAtMost(0xffff)
    }

    private fun load(id: Int): Mesh {
        val data = cache.container(MODEL_ARCHIVE, id) ?: return UNKNOWN_MESH
        return runCatching { mesh(Container.decompress(data)) }.getOrDefault(UNKNOWN_MESH)
    }

    private fun mesh(data: ByteArray): Mesh {
        val format = if (data[data.lastIndex - 1] == (-1).toByte()) -data.last().toInt() else 0
        val footerLength = when (format) {
            1, 2 -> 23
            3 -> 26
            else -> 18
        }
        val footer = ByteBuffer.wrap(data).position(data.size - footerLength)
        val vertices = footer.u16()
        val faces = footer.u16()
        val textures = footer.u8()
        val renderTypes = footer.u8()
        val priority = footer.u8()
        val alpha = footer.u8()
        val faceSkins = footer.u8()
        val materials = if (format == 1 || format == 3) footer.u8() else 0
        val vertexSkins = footer.u8()
        if (format >= 2) footer.u8() // skeletal weights flag
        val xLength = footer.u16()
        val yLength = footer.u16()
        val zLength = footer.u16()
        val indexLength = footer.u16()
        val textureLength = if (format == 1 || format == 3) footer.u16() else 0
        val vertexAttributes = if (format >= 2) footer.u16() else if (vertexSkins == 1) vertices else 0

        val flagsOffset = if (format == 1 || format == 3) textures else 0
        val xOffset = flagsOffset + vertices + faces * 3 + indexLength + vertexAttributes + textureLength +
            (if (alpha == 1) faces else 0) + (if (faceSkins == 1) faces else 0) +
            (if (priority == 255) faces else 0) + (if (renderTypes and 1 == 1) faces else 0) +
            (if (materials == 1) faces * 2 else 0) + (if (format == 0 || format == 2) textures * 6 else 0)
        require(xOffset + xLength + yLength + zLength <= data.size - footerLength)
        val flags = ByteBuffer.wrap(data).position(flagsOffset)
        val xs = ByteBuffer.wrap(data).position(xOffset).limit(xOffset + xLength)
        val ys = ByteBuffer.wrap(data).position(xOffset + xLength).limit(xOffset + xLength + yLength)
        val zs = ByteBuffer.wrap(data).position(xOffset + xLength + yLength).limit(xOffset + xLength + yLength + zLength)
        var x = 0
        var y = 0
        var z = 0
        var horizontal = 0.0
        var vertical = 0
        val coordinates = IntArray(vertices * 3)
        for (i in coordinates.indices step 3) {
            val flag = flags.u8()
            if (flag and 1 != 0) x += xs.signedSmart()
            if (flag and 2 != 0) y += ys.signedSmart()
            if (flag and 4 != 0) z += zs.signedSmart()
            coordinates[i] = x
            coordinates[i + 1] = y
            coordinates[i + 2] = z
            horizontal = maxOf(horizontal, hypot(x.toDouble(), z.toDouble()))
            vertical = maxOf(vertical, abs(y))
        }
        return Mesh(coordinates, Bounds(horizontal, vertical))
    }

    private fun ByteBuffer.u16() = short.toInt() and 0xffff
    private fun ByteBuffer.u8() = get().toInt() and 0xff
    private fun ByteBuffer.signedSmart() = if (get(position()) >= 0) u8() - 64 else u16() - 49152

    private companion object {
        const val MODEL_ARCHIVE = 7
        const val PROJECTION_SCALE = 512.0
        const val UNKNOWN_RADIUS = 512.0
        val UNKNOWN_MESH = Mesh(intArrayOf(), Bounds(0.0, UNKNOWN_RADIUS.toInt()))
        val UNKNOWN_SILHOUETTE = Silhouette(0.0, 0.0, 0.0, 0.0)
    }
}
