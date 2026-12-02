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
        /** Samsung POWERbot VR7000: D-shaped, the round back 34 cm across, 9.7 cm tall, flat lid. */
        val POWERBOT = RobotSpec("POWERbot", radiusM = 0.17f, topHeightM = 0.097f, turretHeightM = 0.097f, turretBackM = 0f)
        /** A round robot with a raised bin at the back (front can be told from the bin). */
        val ROUND_WITH_TURRET = RobotSpec("Round robot", radiusM = 0.18f, topHeightM = 0.091f, turretHeightM = 0.165f, turretBackM = 0.12f)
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

    /** Why nothing was found, so the screen can say what to do. */
    enum class Miss { FEW_POINTS, NO_FLOOR, NOTHING_RAISED, NOT_ROBOT }

    data class Result(val detection: Detection?, val miss: Miss?, val floorY: Float?)

    fun find(points: List<Vec3>, cameraY: Float, spec: RobotSpec = RobotSpec.POWERBOT, knownFloorY: Float? = null): Detection? =
        search(points, cameraY, spec, knownFloorY).detection

    /**
     * Looks for the robot's round outline among raised things on the floor. Real rooms are messy:
     * the robot sits against its dock, cables and boxes touch it, its front may be flat, glossy
     * tops leave holes in the depth map and depth blurs edges. So instead of segmenting one clean
     * object, every raised edge votes for where a circle of the robot's known radius would have its
     * centre (a Hough transform). The round back alone is enough; a touching dock doesn't matter.
     *
     * [near], when given, only accepts a robot within [nearRadius] of it (a tap, or the current fit).
     */
    fun search(
        points: List<Vec3>,
        cameraY: Float,
        spec: RobotSpec = RobotSpec.POWERBOT,
        knownFloorY: Float? = null,
        near: Vec3? = null,
        nearRadius: Float = 0.35f,
        /** Where the camera is: edges facing away from it border the floor it can't see. */
        camera: Vec3? = null,
    ): Result {
        if (points.size < 150) return Result(null, Miss.FEW_POINTS, null)
        val floorY = knownFloorY ?: estimateFloor(points, cameraY) ?: return Result(null, Miss.NO_FLOOR, null)
        val r = spec.radiusM
        val raised = HashMap<Long, Float>() // cell -> highest point
        val floorCells = HashSet<Long>()
        val reach = if (near != null) nearRadius + r * 1.6f else Float.MAX_VALUE
        for (p in points) {
            if (near != null && hypot(p.x - near.x, p.z - near.z) > reach) continue
            val h = p.y - floorY
            val k = key(cellOf(p.x), cellOf(p.z))
            when {
                h < -0.05f -> Unit
                h < 0.025f -> floorCells += k
                h <= 0.28f -> { val prev = raised[k]; if (prev == null || h > prev) raised[k] = h }
            }
        }
        if (raised.size < 20) return Result(null, Miss.NOTHING_RAISED, floorY)
        floorCells.removeAll(raised.keys)

        // Edges: raised cells next to seen floor, or (on the side away from the camera) next to
        // the floor hidden behind the object.
        fun farther(a: Long, b: Long): Boolean {
            val c = camera ?: return false
            val da = hypot((cx(a) + 0.5f) * CELL_M - c.x, (cz(a) + 0.5f) * CELL_M - c.z)
            val db = hypot((cx(b) + 0.5f) * CELL_M - c.x, (cz(b) + 0.5f) * CELL_M - c.z)
            return db > da + CELL_M * 0.5f
        }
        val boundary = raised.keys.filter { c ->
            neighbours(c).any { n -> n in floorCells || (n !in raised && farther(c, n)) }
        }
        if (boundary.size < 8) return Result(null, Miss.NOT_ROBOT, floorY)
        val acc = HashMap<Long, Float>()
        val radii = floatArrayOf(r * 0.88f, r * 0.96f, r * 1.04f, r * 1.12f)
        val steps = 90
        for (b in boundary) {
            val bx = (cx(b) + 0.5f) * CELL_M; val bz = (cz(b) + 0.5f) * CELL_M
            for (i in 0 until steps) {
                val t = (2 * PI * i / steps).toFloat()
                val dx = cos(t); val dz = sin(t)
                // Only vote inwards: halfway to that centre must not be floor.
                if (key(cellOf(bx + dx * r * 0.5f), cellOf(bz + dz * r * 0.5f)) in floorCells) continue
                for (rad in radii) {
                    val k = key(cellOf(bx + dx * rad), cellOf(bz + dz * rad))
                    acc[k] = (acc[k] ?: 0f) + 1f
                }
            }
        }
        if (acc.isEmpty()) return Result(null, Miss.NOT_ROBOT, floorY)
        fun smoothed(k: Long): Float {
            var sum = 0f
            for (dx in -1..1) for (dz in -1..1) sum += acc[key(cx(k) + dx, cz(k) + dz)] ?: 0f
            return sum
        }
        val peaks = ArrayList<Long>()
        for (k in acc.keys.sortedByDescending { smoothed(it) }) {
            if (peaks.size >= 10) break
            if (peaks.any { abs(cx(it) - cx(k)) <= 3 && abs(cz(it) - cz(k)) <= 3 }) continue
            peaks += k
        }

        var best: Detection? = null
        for (peak in peaks) {
            var px = (cx(peak) + 0.5f) * CELL_M; var pz = (cz(peak) + 0.5f) * CELL_M
            if (near != null && hypot(px - near.x, pz - near.z) > nearRadius) continue
            val v = validate(px, pz, r, raised, floorCells, boundary) ?: continue
            // Refine: a circle of the robot's radius through the edges lying right on it
            // (the dock and the flat front sit off the circle and are left out).
            val edge = v.support.map { (cx(it) + 0.5f) * CELL_M to (cz(it) + 0.5f) * CELL_M }
            repeat(3) {
                val on = edge.filter { (x, z) -> abs(hypot(x - px, z - pz) - r) < 0.025f }
                if (on.size < 6) return@repeat
                // One Gauss-Newton step of the fixed-radius fit: move the centre so on-edge points sit at r.
                var gx = 0f; var gz = 0f
                for ((x, z) in on) {
                    val d = hypot(x - px, z - pz).coerceAtLeast(1e-4f)
                    val e = d - r
                    gx += e * (x - px) / d; gz += e * (z - pz) / d
                }
                px += gx / on.size; pz += gz / on.size
            }
            // Depth can't reliably tell a D-shaped robot's front (a dock hides the straight edge):
            // the front then comes from the learned lid, the marker, or one twist by the technician.
            val yaw = turretYaw(px, pz, spec, raised)
            val d = Detection(Vec3(px, floorY, pz), floorY, yaw, v.score)
            if (best == null || d.confidence > best.confidence) best = d
        }
        val found = best?.takeIf { it.confidence >= 0.5f }
        return Result(found, if (found == null) Miss.NOT_ROBOT else null, floorY)
    }

    /** Optional trace of why candidates were rejected (tests and on-device diagnostics). */
    @Volatile var trace: ((String) -> Unit)? = null
    private class Check(val score: Float, val support: List<Long>)

    /** Is there really a robot-sized round raised thing centred here? */
    private fun validate(px: Float, pz: Float, r: Float, raised: Map<Long, Float>, floor: Set<Long>, boundary: List<Long>): Check? {
        var seenIn = 0; var raisedIn = 0; var totalIn = 0
        var seenOut = 0; var raisedOut = 0
        val span = ((r * 1.5f) / CELL_M).toInt() + 1
        val c0x = cellOf(px); val c0z = cellOf(pz)
        for (dx in -span..span) for (dz in -span..span) {
            val k = key(c0x + dx, c0z + dz)
            val d = hypot((c0x + dx + 0.5f) * CELL_M - px, (c0z + dz + 0.5f) * CELL_M - pz)
            val isRaised = k in raised
            val seen = isRaised || k in floor
            if (d < r * 0.75f) { totalIn++; if (seen) seenIn++; if (isRaised) raisedIn++ }
            else if (d in r * 1.2f..r * 1.45f) { if (seen) seenOut++; if (isRaised) raisedOut++ }
        }
        if (seenIn < totalIn * 0.2f) { trace?.invoke("reject %.2f,%.2f: seenIn < totalIn * 0.2f".format(px, pz)); return null }
        val inside = raisedIn.toFloat() / seenIn
        if (inside < 0.6f) { trace?.invoke("reject %.2f,%.2f: inside < 0.6f".format(px, pz)); return null }
        // Not just part of something much bigger (the dock touches one side; that's fine).
        if (seenOut > 8 && raisedOut.toFloat() / seenOut > 0.7f) { trace?.invoke("reject %.2f,%.2f: seenOut > 8 && raisedOut.toFloat() / seenOut > 0.7f".format(px, pz)); return null }
        val support = boundary.filter { abs(hypot((cx(it) + 0.5f) * CELL_M - px, (cz(it) + 0.5f) * CELL_M - pz) - r) <= 0.04f }
        // The edge must follow the circle round at least a quarter turn (a box side can't).
        val sectors = support.map {
            val a = atan2((cz(it) + 0.5f) * CELL_M - pz, (cx(it) + 0.5f) * CELL_M - px)
            (((a + PI) / (2 * PI) * 12).toInt()).coerceIn(0, 11)
        }.toSet().size
        if (sectors < 3 || support.size < 8) { trace?.invoke("reject %.2f,%.2f: sectors < 3 || support.size < 8".format(px, pz)); return null }
        // Most edges around here must lie on that circle: straight box edges or table legs don't.
        val around = boundary.count { hypot((cx(it) + 0.5f) * CELL_M - px, (cz(it) + 0.5f) * CELL_M - pz) in r * 0.5f..r * 1.5f }
        if (support.size < around * 0.45f) { trace?.invoke("reject %.2f,%.2f: support.size < around * 0.45f".format(px, pz)); return null }
        // Looking outward from the centre, the raised area ends at the rim (or just past it where
        // the dock is). Something much bigger keeps going in most directions.
        var long = 0
        for (i in 0 until 24) {
            val t = (2 * PI * i / 24).toFloat()
            var d = r * 0.5f
            var raisedAll = true
            while (d < r * 1.6f) {
                if (key(cellOf(px + cos(t) * d), cellOf(pz + sin(t) * d)) !in raised) { raisedAll = false; break }
                d += 0.01f
            }
            if (raisedAll) long++
        }
        if (long > 10) { trace?.invoke("reject %.2f,%.2f: extends past the rim in %d/24 directions".format(px, pz, long)); return null }
        // No floor edge inside the rim: the robot's top is whole (a box corner's edge cuts through).
        // (Only real floor counts: the turret's shadow on the top is not floor.)
        val inner = boundary.count { c ->
            hypot((cx(c) + 0.5f) * CELL_M - px, (cz(c) + 0.5f) * CELL_M - pz) < r * 0.7f && neighbours(c).any { it in floor }
        }
        if (inner > maxOf(2, support.size / 10)) { trace?.invoke("reject %.2f,%.2f: inner > maxOf(2, support.size / 10)".format(px, pz)); return null }
        // And they must really curve like the rim: a circle fitted through them has the robot's
        // radius and fits them tightly (a box corner fits a circle badly).
        val pts = support.map { (cx(it) + 0.5f) * CELL_M to (cz(it) + 0.5f) * CELL_M }
        val fit = fitCircle(pts) ?: return null
        if (fit.third !in r * 0.75f..r * 1.3f) { trace?.invoke("reject %.2f,%.2f: fit.third !in r * 0.75f..r * 1.3f".format(px, pz)); return null }
        // Trimmed: the flat front, the dock and the turret's shadow put a few edges off the circle.
        val errs = pts.map { p -> abs(hypot(p.first - fit.first, p.second - fit.second) - fit.third) }.sorted()
        val kept = errs.take(maxOf(6, (errs.size * 0.75f).toInt()))
        val rms = sqrt(kept.sumOf { (it * it).toDouble() } / kept.size)
        if (rms > 0.02) { trace?.invoke("reject %.2f,%.2f: rms %.3f".format(px, pz, rms)); return null }
        val expectedEdge = (2 * PI * r / CELL_M).toFloat()
        val tight = 1f - (rms.toFloat() / 0.02f).coerceIn(0f, 1f)
        val sizeOk = 1f - (abs(fit.third - r) / (r * 0.3f)).coerceIn(0f, 1f)
        val score = 0.3f * (sectors / 12f) + 0.2f * inside + 0.15f * (support.size / (expectedEdge * 0.6f)).coerceAtMost(1f) +
            0.2f * tight + 0.15f * sizeOk
        return Check(score.coerceIn(0f, 1f), support)
    }

    /** The raised turret (dust bin) is behind the centre: its direction gives the front. */
    private fun turretYaw(px: Float, pz: Float, spec: RobotSpec, raised: Map<Long, Float>): Float? {
        if (spec.turretHeightM - spec.topHeightM < 0.02f) return null // flat lid: no turret to read
        val inside = raised.filter { (k, _) -> hypot((cx(k) + 0.5f) * CELL_M - px, (cz(k) + 0.5f) * CELL_M - pz) < spec.radiusM * 0.85f }
        if (inside.size < 20) return null
        val hs = inside.values.sorted()
        val body = hs[hs.size / 3]
        val turret = inside.filter { it.value > body + (spec.turretHeightM - spec.topHeightM) * 0.5f }.keys
        if (turret.size < 6 || turret.size > inside.size * 0.5f) return null
        val tx = (turret.map { cx(it) }.average().toFloat() + 0.5f) * CELL_M
        val tz = (turret.map { cz(it) }.average().toFloat() + 0.5f) * CELL_M
        val back = hypot(tx - px, tz - pz)
        return if (back in spec.turretBackM * 0.4f..spec.turretBackM * 1.6f) atan2(px - tx, pz - tz) else null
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
