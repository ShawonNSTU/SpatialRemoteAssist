package com.spatialremoteassist.core.ar

import com.spatialremoteassist.core.model.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Placing the AR frame on a real robot.
 *
 * When the technician taps the middle of the robot, the screen ray passes over the robot's top
 * and would hit the floor some way behind it. Intersecting the ray with the plane of the robot's
 * top (floor + body height) instead puts the centre where the robot actually is.
 */
object RobotAlignment {
    /** Height of the POWERbot's body top above the floor, metres. */
    const val TOP_HEIGHT_M = 0.097f

    /** Robot centre on the floor under a tap on the robot's top, or null if the ray never gets there. */
    fun centreFromTap(origin: Vec3, dir: Vec3, floorY: Float, topHeight: Float = TOP_HEIGHT_M, maxDistance: Float = 4f): Vec3? {
        val top = Sketching.hitHorizontal(origin, dir, floorY + topHeight, maxDistance) ?: return null
        return Vec3(top.x, floorY, top.z)
    }

    /** Yaw (about +Y, 0 = +Z) that points the robot's front at [toward]. */
    fun yawToward(centre: Vec3, toward: Vec3): Float = atan2(toward.x - centre.x, toward.z - centre.z)

    /** Quaternion (x, y, z, w) for a yaw about +Y. */
    fun yawQuat(yaw: Float): FloatArray = floatArrayOf(0f, kotlin.math.sin(yaw / 2), 0f, kotlin.math.cos(yaw / 2))
}

/**
 * Low-pass filter for label positions so labels don't shake with tracking noise, but follow
 * quickly when the phone really moves (big jumps snap straight through).
 */
class ScreenSmoother(private val alpha: Float = 0.3f, private val snapPx: Float = 140f) {
    private val last = HashMap<String, Pair<Float, Float>>()

    fun smooth(key: String, x: Float, y: Float): Pair<Float, Float> {
        val prev = last[key]
        val out = if (prev == null || hypot(x - prev.first, y - prev.second) > snapPx) x to y
        else (prev.first + (x - prev.first) * alpha) to (prev.second + (y - prev.second) * alpha)
        last[key] = out
        return out
    }

    /** Forget labels that are no longer shown. */
    fun retain(keys: Set<String>) { last.keys.retainAll(keys) }
}

/**
 * Lays out AR labels so they never overlap each other or the screen's own panels. Labels are
 * placed in priority order (lower number first); each tries a few spots around its anchor point and
 * is dropped if none is free, so the most important information always wins.
 */
object LabelLayout {
    data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun overlaps(o: Rect, pad: Float) =
            left < o.right + pad && right + pad > o.left && top < o.bottom + pad && bottom + pad > o.top
    }

    data class Item(val key: String, val anchorX: Float, val anchorY: Float, val width: Float, val height: Float, val priority: Int)
    data class Placed(val key: String, val x: Float, val y: Float, val anchorX: Float, val anchorY: Float, val slot: Int = 0)

    fun place(
        items: List<Item>,
        screenW: Float,
        screenH: Float,
        avoid: List<Rect> = emptyList(),
        maxCount: Int = 4,
        gap: Float = 14f,
        pad: Float = 6f,
        /** Slot each label used last frame: tried first, so labels don't hop between sides. */
        preferred: Map<String, Int> = emptyMap(),
    ): List<Placed> {
        val taken = ArrayList<Rect>(avoid)
        val out = ArrayList<Placed>()
        for (it in items.sortedBy { it.priority }) {
            if (out.size >= maxCount) break
            if (it.anchorX !in 0f..screenW || it.anchorY !in 0f..screenH) continue
            val candidates = listOf(
                it.anchorX - it.width / 2 to it.anchorY + gap, // below, centred
                it.anchorX - it.width / 2 to it.anchorY - gap - it.height, // above
                it.anchorX + gap to it.anchorY - it.height / 2, // right
                it.anchorX - gap - it.width to it.anchorY - it.height / 2, // left
                it.anchorX - it.width / 2 to it.anchorY + gap + it.height + pad, // further below
                it.anchorX - it.width / 2 to it.anchorY - 2 * (gap + it.height), // further above
            )
            val first = preferred[it.key]?.takeIf { s -> s in candidates.indices }
            val order = if (first == null) candidates.indices.toList() else listOf(first) + candidates.indices.filter { i -> i != first }
            val spot = order.map { i ->
                val (x, y) = candidates[i]
                // Keep on screen.
                Triple(i, x.coerceIn(4f, (screenW - it.width - 4f).coerceAtLeast(4f)), y.coerceIn(4f, (screenH - it.height - 4f).coerceAtLeast(4f)))
            }.firstOrNull { (_, x, y) ->
                val r = Rect(x, y, x + it.width, y + it.height)
                taken.none { t -> r.overlaps(t, pad) }
            } ?: continue
            taken += Rect(spot.second, spot.third, spot.second + it.width, spot.third + it.height)
            out += Placed(it.key, spot.second, spot.third, it.anchorX, it.anchorY, spot.first)
        }
        return out
    }

    /** Rough label size for a text: average glyph width times length, plus padding. */
    fun estimateWidth(text: String, pxPerChar: Float, padding: Float): Float = text.length * pxPerChar + padding

    internal fun nearlyEqual(a: Float, b: Float) = abs(a - b) < 0.5f
}
