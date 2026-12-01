package com.spatialremoteassist.core.ar

import com.spatialremoteassist.core.model.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shape of a robot model, as the device profile gives it (the app knows which robot it is talking
 * to, so it knows exactly what to look for). Heights are above the floor; the turret is the raised
 * dust-bin block at the back, which tells the front from the back.
 */
data class RobotSpec(
    val model: String,
    val radiusM: Float,
    val topHeightM: Float,
    val turretHeightM: Float,
    /** Distance of the turret's centre behind the robot's centre. */
    val turretBackM: Float,
) {
    companion object {
        val POWERBOT = RobotSpec("Samsung POWERbot", radiusM = 0.18f, topHeightM = 0.091f, turretHeightM = 0.165f, turretBackM = 0.12f)
    }
}

/**
 * Finds a known robot in a cloud of 3D points from the phone's depth sensor, with no marker, no
 * training data and no tap: the robot is the only object of its size whose top sits at its height
 * above the floor. Returns its centre on the floor and, when the turret is visible, which way it faces.
 */
object RobotFinder {
    data class Detection(
        /** Centre of the robot's footprint, on the floor. */
        val centre: Vec3,
        val floorY: Float,
        /** Direction of the front (yaw about +Y, front = +Z at 0), or null if it can't be told. */
        val yaw: Float?,
        /** 0..1: how much of the expected top was seen and how well its size matches. */
        val confidence: Float,
    )

    const val CELL_M = 0.02f

    /**
     * The floor is the lowest layer of points that is a big share of what the camera sees (the
     * robot's top is a layer too, but a smaller one, and it is above the floor).
     */
    fun estimateFloor(points: List<Vec3>, cameraY: Float): Float? {
        val ys = points.asSequence().map { it.y }.filter { it < cameraY - 0.25f }.toList()
        if (ys.size < 60) return null
        val min = ys.min()
        val bins = IntArray(((cameraY - min) / 0.01f).toInt().coerceIn(1, 400) + 1)
        ys.forEach { y -> bins[((y - min) / 0.01f).toInt().coerceIn(0, bins.size - 1)]++ }
        // Smooth over 3 cm: depth noise spreads one surface over a few bins.
        val smooth = IntArray(bins.size) { i -> (maxOf(0, i - 1)..minOf(bins.size - 1, i + 1)).sumOf { bins[it] } }
        val peak = smooth.max()
        if (peak < 30) return null
        val first = smooth.indices.first { smooth[it] >= peak * 0.35f }
        // Walk up to that layer's own peak.
        var i = first
        while (i + 1 < smooth.size && smooth[i + 1] >= smooth[i]) i++
        // Average the points in that layer for sub-centimetre height.
        val centre = min + (i + 0.5f) * 0.01f
        val layer = ys.filter { abs(it - centre) < 0.02f }
        return if (layer.isEmpty()) centre else layer.average().toFloat()
    }

    fun find(points: List<Vec3>, cameraY: Float, spec: RobotSpec = RobotSpec.POWERBOT, knownFloorY: Float? = null): Detection? {
        val floorY = knownFloorY ?: estimateFloor(points, cameraY) ?: return null
        // Points that could be on the robot's top or turret.
        val low = spec.topHeightM - 0.045f
        val high = spec.turretHeightM + 0.035f
        val cells = HashMap<Long, Float>() // cell -> highest point in it
        for (p in points) {
            val h = p.y - floorY
            if (h < low || h > high) continue
            val k = key(cellOf(p.x), cellOf(p.z))
            val prev = cells[k]
            if (prev == null || h > prev) cells[k] = h
        }
        if (cells.isEmpty()) return null

        val expectedArea = (PI * spec.radiusM * spec.radiusM).toFloat()
        val maxSpan = spec.radiusM * 2 * 1.35f
        var best: Detection? = null
        for (component in components(cells.keys)) {
            val area = component.size * CELL_M * CELL_M
            if (area < expectedArea * 0.22f) continue
            val xs = component.map { cx(it) }
            val zs = component.map { cz(it) }
            val spanX = (xs.max() - xs.min()) * CELL_M + CELL_M
            val spanZ = (zs.max() - zs.min()) * CELL_M + CELL_M
            // Too big: a sofa, a low table, a box of the wrong size.
            if (spanX > maxSpan || spanZ > maxSpan) continue
            if (area > expectedArea * 1.45f) continue

            val centroidX = (xs.average().toFloat() + 0.5f) * CELL_M
            val centroidZ = (zs.average().toFloat() + 0.5f) * CELL_M
            // The rim seen from the side is an arc: a circle fit finds the centre even when part
            // of the top is out of view or hidden.
            val edge = component.filter { c -> neighbours(c).any { it !in component } }
            val fit = fitCircle(edge.map { (cx(it) + 0.5f) * CELL_M to (cz(it) + 0.5f) * CELL_M })
            val (centreX, centreZ, radius) = if (fit != null && fit.third in spec.radiusM * 0.72f..spec.radiusM * 1.25f &&
                hypot(fit.first - centroidX, fit.second - centroidZ) < spec.radiusM * 0.8f
            ) fit else {
                // No good arc: only trust a mostly complete top.
                if (area < expectedArea * 0.55f) continue
                Triple(centroidX, centroidZ, sqrt(area / PI.toFloat()))
            }
            val sizeMatch = 1f - (abs(radius - spec.radiusM) / spec.radiusM).coerceAtMost(1f)
            val coverage = (area / expectedArea).coerceAtMost(1f)
            val confidence = (0.55f * coverage + 0.45f * sizeMatch).coerceIn(0f, 1f)

            // The turret: the highest cells, sitting behind the centre.
            val turret = component.filter { (cells[it] ?: 0f) > (spec.topHeightM + spec.turretHeightM) / 2 + 0.01f }
            val yaw = if (turret.size >= 6) {
                val tx = (turret.map { cx(it) }.average().toFloat() + 0.5f) * CELL_M
                val tz = (turret.map { cz(it) }.average().toFloat() + 0.5f) * CELL_M
                val back = hypot(tx - centreX, tz - centreZ)
                if (back in spec.turretBackM * 0.4f..spec.turretBackM * 1.6f) atan2(centreX - tx, centreZ - tz) else null
            } else null

            val d = Detection(Vec3(centreX, floorY, centreZ), floorY, yaw, confidence)
            if (best == null || d.confidence > best.confidence) best = d
        }
        return best?.takeIf { it.confidence >= 0.45f }
    }

    /** Least-squares circle through points (Kåsa fit): centre x, centre z, radius. */
    fun fitCircle(pts: List<Pair<Float, Float>>): Triple<Float, Float, Float>? {
        if (pts.size < 6) return null
        val mx = pts.map { it.first }.average(); val mz = pts.map { it.second }.average()
        var suu = 0.0; var svv = 0.0; var suv = 0.0; var suuu = 0.0; var svvv = 0.0; var suvv = 0.0; var svuu = 0.0
        for ((x, z) in pts) {
            val u = x - mx; val v = z - mz
            suu += u * u; svv += v * v; suv += u * v
            suuu += u * u * u; svvv += v * v * v; suvv += u * v * v; svuu += v * u * u
        }
        val det = suu * svv - suv * suv
        if (abs(det) < 1e-12) return null
        val b1 = 0.5 * (suuu + suvv); val b2 = 0.5 * (svvv + svuu)
        val uc = (b1 * svv - b2 * suv) / det
        val vc = (suu * b2 - suv * b1) / det
        val r = sqrt(uc * uc + vc * vc + (suu + svv) / pts.size)
        return Triple((uc + mx).toFloat(), (vc + mz).toFloat(), r.toFloat())
    }

    private fun cellOf(v: Float) = floor(v / CELL_M).toInt()
    private fun key(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xffffffffL)
    private fun cx(k: Long) = (k shr 32).toInt()
    private fun cz(k: Long) = k.toInt()
    private fun neighbours(k: Long): List<Long> {
        val x = cx(k); val z = cz(k)
        return listOf(key(x + 1, z), key(x - 1, z), key(x, z + 1), key(x, z - 1))
    }

    /** Groups touching cells (a one-cell gap is bridged: depth has small holes on glossy tops). */
    private fun components(cells: Set<Long>): List<Set<Long>> {
        val seen = HashSet<Long>()
        val out = ArrayList<Set<Long>>()
        for (start in cells) {
            if (!seen.add(start)) continue
            val group = HashSet<Long>().apply { add(start) }
            val queue = ArrayDeque<Long>().apply { add(start) }
            while (queue.isNotEmpty()) {
                val c = queue.removeFirst()
                val x = cx(c); val z = cz(c)
                for (dx in -2..2) for (dz in -2..2) {
                    val n = key(x + dx, z + dz)
                    if (n in cells && seen.add(n)) { group += n; queue += n }
                }
            }
            out += group
        }
        return out
    }
}

/**
 * Turns single detections into one confident placement: the robot must be found in the same spot
 * several times in a row, so a passing chair or a noisy frame never places it.
 */
class RobotLock(private val needed: Int = 3, private val agreeM: Float = 0.05f) {
    private val recent = ArrayList<RobotFinder.Detection>()

    /** The latest candidate, for drawing a "found it" hint while it settles. */
    var candidate: RobotFinder.Detection? = null
        private set

    val progress: Float get() = (recent.size.toFloat() / needed).coerceAtMost(1f)

    fun reset() { recent.clear(); candidate = null }

    /** Adds a detection (or a miss); returns the settled result once enough agree. */
    fun offer(d: RobotFinder.Detection?): RobotFinder.Detection? {
        if (d == null) {
            if (recent.isNotEmpty()) recent.removeAt(0)
            if (recent.isEmpty()) candidate = null
            return null
        }
        candidate = d
        recent.removeAll { hypot(it.centre.x - d.centre.x, it.centre.z - d.centre.z) > agreeM }
        recent += d
        while (recent.size > needed + 2) recent.removeAt(0)
        if (recent.size < needed) return null
        val xs = recent.map { it.centre.x }.sorted(); val zs = recent.map { it.centre.z }.sorted()
        val ys = recent.map { it.floorY }.sorted()
        val yaws = recent.mapNotNull { it.yaw }
        // Circular mean, and only when most frames saw the turret and agree.
        val yaw = if (yaws.size * 2 >= recent.size) {
            val s = yaws.sumOf { sin(it.toDouble()) }; val c = yaws.sumOf { cos(it.toDouble()) }
            val mean = atan2(s, c).toFloat()
            mean.takeIf { yaws.all { y -> angleBetween(y, mean) < 0.45f } }
        } else null
        return RobotFinder.Detection(
            Vec3(xs[xs.size / 2], ys[ys.size / 2], zs[zs.size / 2]), ys[ys.size / 2], yaw,
            recent.map { it.confidence }.average().toFloat(),
        )
    }

    companion object {
        fun angleBetween(a: Float, b: Float): Float {
            var d = (a - b) % (2 * PI.toFloat())
            if (d > PI) d -= 2 * PI.toFloat()
            if (d < -PI) d += 2 * PI.toFloat()
            return abs(d)
        }
    }
}
