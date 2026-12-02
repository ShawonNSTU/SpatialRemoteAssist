package com.spatialremoteassist.core

import com.spatialremoteassist.core.ar.RobotShape
import com.spatialremoteassist.core.model.Vec3
import com.spatialremoteassist.core.replay.SupportRecording
import com.spatialremoteassist.core.replay.SupportReplay
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Record for support" end to end: a synthetic recording (camera walking round the robot against
 * its dock, with hand shake, depth noise and blur) is written in the app's format, read back,
 * replayed through the app's AR logic, and the overlay is drawn on the frames for a visual check
 * (build/replay/contact.png). Set SRA_RECORDING=/path/to/recording.zip to replay a real one.
 */
class SupportReplayTest {
    private val floorY = -1.0f
    private val robot = Vec3(0.05f, floorY, -1.0f)
    private val yaw = 1.2f
    private val imgW = 640; private val imgH = 480
    private val depW = 160; private val depH = 120
    private val fx = 500f

    /** Height and shade of the scene at (x, z): floor tiles, the VR7000, its dock. */
    private fun surface(x: Float, z: Float): Pair<Float, Float> {
        val dx = x - robot.x; val dz = z - robot.z
        val front = dx * sin(yaw) + dz * cos(yaw)
        val side = dx * cos(yaw) - dz * sin(yaw)
        val r = RobotShape.BACK_RADIUS
        val onRobot = (front <= 0f && hypot(dx, dz) < r) || (front in 0f..RobotShape.FRONT && abs(side) < r)
        if (onRobot) {
            val rim = (front <= 0f && hypot(dx, dz) > r - 0.03f) || (front > 0f && (abs(side) > r - 0.03f || front > RobotShape.FRONT - 0.03f))
            val bin = abs(side) < 0.055f && front in -0.11f..0.07f
            return 0.097f to when { rim -> 0.72f; bin -> 0.12f; else -> 0.06f }
        }
        if (front in RobotShape.FRONT..RobotShape.FRONT + 0.11f && abs(side) < 0.16f) return 0.12f to 0.1f // dock
        val tile = if (((x * 1.6f).toInt() + (z * 1.6f).toInt()) % 2 == 0) 0.83f else 0.8f
        val grout = (x * 1.6f % 1f).let { it < 0.01f || it > 0.99f } || (z * 1.6f % 1f).let { it < 0.01f || it > 0.99f }
        return 0f to if (grout) 0.6f else tile
    }

    private fun lookAt(eye: Vec3, target: Vec3): FloatArray {
        var f = target - eye
        f = f * (1f / sqrt(f.x * f.x + f.y * f.y + f.z * f.z))
        fun cross(a: Vec3, b: Vec3) = Vec3(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x)
        var right = cross(f, Vec3(0f, 1f, 0f))
        right = right * (1f / sqrt(right.x * right.x + right.y * right.y + right.z * right.z))
        val up = cross(right, f)
        return floatArrayOf(right.x, right.y, right.z, 0f, up.x, up.y, up.z, 0f, -f.x, -f.y, -f.z, 0f, eye.x, eye.y, eye.z, 1f)
    }

    /** Ray-marches the scene: shade per image pixel and depth (mm) per depth pixel. */
    private fun shoot(pose: FloatArray, u: Float, v: Float, cx: Float, cy: Float, f: Float): Pair<Float, Float>? {
        val a = (u - cx) / f; val b = -(v - cy) / f
        val dx = pose[0] * a + pose[4] * b - pose[8]
        val dy = pose[1] * a + pose[5] * b - pose[9]
        val dz = pose[2] * a + pose[6] * b - pose[10]
        var t = 0.2f
        while (t < 4f) {
            val x = pose[12] + dx * t; val y = pose[13] + dy * t; val z = pose[14] + dz * t
            val (h, shade) = surface(x, z)
            if (y <= floorY + h) return t to shade
            t += 0.004f
        }
        return null
    }

    private fun synthesize(file: File, frames: Int, rnd: Random) {
        SupportRecording.Writer(file.outputStream(), SupportRecording.Header("synthetic", "test", "POWERbot VR7000")).use { w ->
            for (i in 0 until frames) {
                val t = i / 5f
                val ang = -0.6f + t * 0.12f
                val eye = Vec3(robot.x + 1.0f * sin(ang) + (rnd.nextFloat() - 0.5f) * 0.02f, floorY + 1.05f + (rnd.nextFloat() - 0.5f) * 0.02f, robot.z + 1.0f * cos(ang))
                val target = Vec3(robot.x + (rnd.nextFloat() - 0.5f) * 0.06f, floorY, robot.z + (rnd.nextFloat() - 0.5f) * 0.06f)
                val pose = lookAt(eye, target)
                val img = BufferedImage(imgW, imgH, BufferedImage.TYPE_INT_RGB)
                for (v in 0 until imgH) for (u in 0 until imgW) {
                    val s = shoot(pose, u + 0.5f, v + 0.5f, imgW / 2f, imgH / 2f, fx)?.second ?: 0.3f
                    val g = (s * 255).toInt().coerceIn(0, 255)
                    img.setRGB(u, v, (g shl 16) or (g shl 8) or g)
                }
                val jpeg = ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
                val df = fx * depW / imgW
                val depth = ShortArray(depW * depH) { k ->
                    val u = k % depW; val v = k / depW
                    val d = shoot(pose, u + 0.5f, v + 0.5f, depW / 2f, depH / 2f, df)?.first ?: 0f
                    if (d == 0f || rnd.nextFloat() < 0.1f) 0 else (d * 1000f * (1f + (rnd.nextFloat() - 0.5f) * 0.016f)).toInt().toShort()
                }
                w.frame(
                    SupportRecording.FrameMeta(i, (t * 1000).toLong(), pose.toList(), fx, fx, imgW / 2f, imgH / 2f, imgW, imgH, depW, depH),
                    jpeg, depth,
                )
            }
        }
    }

    @Test
    fun `a recorded session replays through the AR logic and the overlay lands on the robot`() {
        val out = File("build/replay").apply { mkdirs() }
        val env = System.getenv("SRA_RECORDING")?.let(::File)?.takeIf { it.exists() }
        val file = env ?: File(out, "synthetic.zip").also { synthesize(it, 30, Random(9)) }
        val (_, frames) = SupportRecording.read(file)
        assertTrue(frames.isNotEmpty())
        val results = SupportReplay.run(frames)
        drawContactSheet(frames, results, File(out, "contact.png"))
        if (env != null) return // a real recording: the contact sheet is the result

        val placed = assertNotNull(results.last().placement, "robot never placed: " + results.map { it.miss })
        val err = hypot(placed.x - robot.x, placed.z - robot.z)
        assertTrue(err < 0.05f, "placed ${"%.3f".format(err)} m from the robot")
        val firstPlaced = results.indexOfFirst { it.placement != null }
        assertTrue(firstPlaced in 0..8, "placed after $firstPlaced frames")
        val changes = results.zipWithNext().count { (a, b) -> a.placement != null && a.placement != b.placement }
        assertTrue(changes <= 1, "placement moved $changes times while the camera walked and shook")
    }

    private fun drawContactSheet(frames: List<SupportRecording.Frame>, results: List<SupportReplay.FrameResult>, file: File) {
        val pick = results.indices.filter { it % maxOf(1, results.size / 6) == 0 }.take(6)
        val tw = 320; val th = 240
        val sheet = BufferedImage(tw * 3, th * 2, BufferedImage.TYPE_INT_RGB)
        val g = sheet.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        pick.forEachIndexed { k, i ->
            val img = ImageIO.read(frames[i].jpeg.inputStream())
            val ox = (k % 3) * tw; val oy = (k / 3) * th
            val sx = tw.toFloat() / img.width; val sy = th.toFloat() / img.height
            g.drawImage(img, ox, oy, tw, th, null)
            val r = results[i]
            g.color = Color(94, 224, 212)
            r.scan.forEach { (x, y) -> g.fillOval((ox + x * sx).toInt() - 1, (oy + y * sy).toInt() - 1, 3, 3) }
            g.stroke = BasicStroke(2f)
            val pts = r.outline
            for (j in pts.indices) {
                val (x0, y0) = pts[j]; val (x1, y1) = pts[(j + 1) % pts.size]
                g.drawLine((ox + x0 * sx).toInt(), (oy + y0 * sy).toInt(), (ox + x1 * sx).toInt(), (oy + y1 * sy).toInt())
            }
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 13)
            g.color = Color.BLACK
            g.fillRect(ox, oy, tw, 18)
            g.color = Color.WHITE
            val state = if (r.placement != null) "LOCKED (front: twist once)" else "scanning (${r.miss?.name?.lowercase() ?: "candidate"})"
            g.drawString("frame ${r.index} · ${r.points} pts · $state", ox + 6, oy + 13)
        }
        g.dispose()
        ImageIO.write(sheet, "png", file)
    }
}
