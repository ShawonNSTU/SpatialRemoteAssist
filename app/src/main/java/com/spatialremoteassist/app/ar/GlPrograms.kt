package com.spatialremoteassist.app.ar

import android.opengl.GLES11Ext
import android.opengl.GLES20
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.spatialremoteassist.core.model.RobotPart
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun floatBuffer(data: FloatArray): FloatBuffer =
    ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(data); position(0) }

internal fun compileProgram(vertex: String, fragment: String): Int {
    fun shader(type: Int, src: String): Int = GLES20.glCreateShader(type).also { s ->
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "Shader compile failed: " + GLES20.glGetShaderInfoLog(s) }
    }
    return GLES20.glCreateProgram().also { p ->
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertex))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Program link failed: " + GLES20.glGetProgramInfoLog(p) }
    }
}

/** Draws the camera image full screen, the standard way ARCore apps do. */
internal class BackgroundRenderer {
    var textureId = -1
        private set
    private var program = 0
    private var aPos = 0
    private var aTex = 0
    private val quad = floatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val texCoords = floatBuffer(FloatArray(8))

    fun create() {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        textureId = tex[0]
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, textureId)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        program = compileProgram(
            """
            attribute vec4 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_TexCoord;
            void main() { gl_Position = a_Position; v_TexCoord = a_TexCoord; }
            """.trimIndent(),
            """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 v_TexCoord;
            uniform samplerExternalOES u_Texture;
            void main() { gl_FragColor = texture2D(u_Texture, v_TexCoord); }
            """.trimIndent(),
        )
        aPos = GLES20.glGetAttribLocation(program, "a_Position")
        aTex = GLES20.glGetAttribLocation(program, "a_TexCoord")
    }

    fun draw(frame: Frame) {
        if (frame.hasDisplayGeometryChanged()) {
            quad.position(0); texCoords.position(0)
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad,
                Coordinates2d.TEXTURE_NORMALIZED, texCoords,
            )
            quad.position(0); texCoords.position(0)
        }
        if (frame.timestamp == 0L) return
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texCoords)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }
}

/** Surface look of a mesh: how glossy it is and whether it has a brushed-metal grain. */
internal data class Material(val specular: Float = 0.15f, val shininess: Float = 16f, val brushed: Boolean = false)

/** A triangle mesh in robot coordinates (metres). */
internal class Mesh(val part: RobotPart?, val color: FloatArray, positions: FloatArray, normals: FloatArray, val material: Material = Material()) {
    val vertexCount = positions.size / 3
    val positions: FloatBuffer = floatBuffer(positions)
    val normals: FloatBuffer = floatBuffer(normals)
}

/**
 * Builds a Samsung POWERbot from simple solids, sized from photos of the real robot:
 * a dark lower body, a wide brushed-silver rim, a glossy black top with a raised plate and
 * three touch buttons, the cyclone dust bin standing at the back with its grey band, a
 * front bumper, and the underside parts the repair steps point at.
 */
internal object RobotGeometry {
    private fun rgb(hex: Long) = floatArrayOf(((hex shr 16) and 0xFF) / 255f, ((hex shr 8) and 0xFF) / 255f, (hex and 0xFF) / 255f)

    private val GLOSS = Material(specular = 0.9f, shininess = 80f)
    private val SATIN = Material(specular = 0.35f, shininess = 24f)
    private val METAL = Material(specular = 0.8f, shininess = 40f, brushed = true)
    private val MATTE = Material(specular = 0.05f, shininess = 8f)

    private class Builder {
        val p = ArrayList<Float>()
        val n = ArrayList<Float>()
        fun tri(a: FloatArray, b: FloatArray, c: FloatArray, normal: FloatArray) {
            for (v in listOf(a, b, c)) { p += v.toList(); n += normal.toList() }
        }
        fun quad(a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray, normal: FloatArray) {
            tri(a, b, c, normal); tri(a, c, d, normal)
        }
        fun build(part: RobotPart?, color: FloatArray, material: Material = Material()) = Mesh(part, color, p.toFloatArray(), n.toFloatArray(), material)
    }

    /** Cylinder (or an arc of one, angles in radians from +X towards +Z) between heights y0 and y1. */
    private fun cylinder(
        cx: Float, cz: Float, r: Float, y0: Float, y1: Float,
        top: Boolean, bottom: Boolean, seg: Int = 64, from: Double = 0.0, to: Double = 2 * PI,
    ): Builder {
        val b = Builder()
        for (i in 0 until seg) {
            val a0 = from + (to - from) * i / seg; val a1 = from + (to - from) * (i + 1) / seg
            val x0 = cx + r * cos(a0).toFloat(); val z0 = cz + r * sin(a0).toFloat()
            val x1 = cx + r * cos(a1).toFloat(); val z1 = cz + r * sin(a1).toFloat()
            val mid = (a0 + a1) / 2
            val normal = floatArrayOf(cos(mid).toFloat(), 0f, sin(mid).toFloat())
            b.quad(floatArrayOf(x0, y0, z0), floatArrayOf(x0, y1, z0), floatArrayOf(x1, y1, z1), floatArrayOf(x1, y0, z1), normal)
            if (top) b.tri(floatArrayOf(cx, y1, cz), floatArrayOf(x1, y1, z1), floatArrayOf(x0, y1, z0), floatArrayOf(0f, 1f, 0f))
            if (bottom) b.tri(floatArrayOf(cx, y0, cz), floatArrayOf(x0, y0, z0), floatArrayOf(x1, y0, z1), floatArrayOf(0f, -1f, 0f))
        }
        return b
    }

    /** Flat ring facing up at height y. */
    private fun annulus(inner: Float, outer: Float, y: Float, cx: Float = 0f, cz: Float = 0f, seg: Int = 64): Builder {
        val b = Builder()
        val up = floatArrayOf(0f, 1f, 0f)
        for (i in 0 until seg) {
            val a0 = 2 * PI * i / seg; val a1 = 2 * PI * (i + 1) / seg
            fun pt(r: Float, a: Double) = floatArrayOf(cx + r * cos(a).toFloat(), y, cz + r * sin(a).toFloat())
            b.quad(pt(inner, a0), pt(inner, a1), pt(outer, a1), pt(outer, a0), up)
        }
        return b
    }

    /** Sloped ring (a cone band) from (r0, y0) to (r1, y1), used for the rim's rounded shoulder. */
    private fun coneBand(r0: Float, y0: Float, r1: Float, y1: Float, seg: Int = 64): Builder {
        val b = Builder()
        val slope = (r0 - r1) / (y1 - y0)
        for (i in 0 until seg) {
            val a0 = 2 * PI * i / seg; val a1 = 2 * PI * (i + 1) / seg
            val mid = (a0 + a1) / 2
            val len = kotlin.math.sqrt(1f + slope * slope)
            val normal = floatArrayOf(cos(mid).toFloat() / len, slope / len, sin(mid).toFloat() / len)
            fun pt(r: Float, y: Float, a: Double) = floatArrayOf(r * cos(a).toFloat(), y, r * sin(a).toFloat())
            b.quad(pt(r0, y0, a0), pt(r1, y1, a0), pt(r1, y1, a1), pt(r0, y0, a1), normal)
        }
        return b
    }

    private fun box(x0: Float, x1: Float, y0: Float, y1: Float, z0: Float, z1: Float): Builder {
        val b = Builder()
        fun v(x: Float, y: Float, z: Float) = floatArrayOf(x, y, z)
        b.quad(v(x0, y1, z0), v(x0, y1, z1), v(x1, y1, z1), v(x1, y1, z0), floatArrayOf(0f, 1f, 0f))
        b.quad(v(x0, y0, z0), v(x1, y0, z0), v(x1, y0, z1), v(x0, y0, z1), floatArrayOf(0f, -1f, 0f))
        b.quad(v(x0, y0, z1), v(x1, y0, z1), v(x1, y1, z1), v(x0, y1, z1), floatArrayOf(0f, 0f, 1f))
        b.quad(v(x0, y0, z0), v(x0, y1, z0), v(x1, y1, z0), v(x1, y0, z0), floatArrayOf(0f, 0f, -1f))
        b.quad(v(x1, y0, z0), v(x1, y1, z0), v(x1, y1, z1), v(x1, y0, z1), floatArrayOf(1f, 0f, 0f))
        b.quad(v(x0, y0, z0), v(x0, y0, z1), v(x0, y1, z1), v(x0, y1, z0), floatArrayOf(-1f, 0f, 0f))
        return b
    }

    /**
     * A flat band following [pts] (anchor frame), [width] metres wide, lying on whatever surface
     * the points sit on. With [dash] the band is broken into dash/gap pieces of that length.
     */
    fun ribbon(pts: List<com.spatialremoteassist.core.model.Vec3>, width: Float, dash: Float = 0f): Mesh {
        val b = Builder()
        val up = floatArrayOf(0f, 1f, 0f)
        var travelled = 0f
        for ((a, c) in pts.zipWithNext()) {
            val dx = c.x - a.x; val dz = c.z - a.z
            val len = kotlin.math.hypot(dx, dz)
            if (len < 1e-5f) continue
            val on = dash <= 0f || ((travelled / dash).toInt() % 2 == 0)
            travelled += len
            if (!on) continue
            val nx = -dz / len * width / 2; val nz = dx / len * width / 2
            b.quad(
                floatArrayOf(a.x + nx, a.y, a.z + nz), floatArrayOf(c.x + nx, c.y, c.z + nz),
                floatArrayOf(c.x - nx, c.y, c.z - nz), floatArrayOf(a.x - nx, a.y, a.z - nz), up,
            )
        }
        return b.build(null, floatArrayOf(1f, 1f, 1f))
    }

    /** Flat triangular arrow head at [tip], pointing away from [from]. */
    fun arrowHead(from: com.spatialremoteassist.core.model.Vec3, tip: com.spatialremoteassist.core.model.Vec3, size: Float): Mesh {
        val dx = tip.x - from.x; val dz = tip.z - from.z
        val len = kotlin.math.hypot(dx, dz).coerceAtLeast(1e-5f)
        val ux = dx / len; val uz = dz / len
        val bx = tip.x - ux * size; val bz = tip.z - uz * size
        val b = Builder()
        b.tri(
            floatArrayOf(tip.x + ux * size * 0.2f, tip.y, tip.z + uz * size * 0.2f),
            floatArrayOf(bx - uz * size * 0.6f, tip.y, bz + ux * size * 0.6f),
            floatArrayOf(bx + uz * size * 0.6f, tip.y, bz - ux * size * 0.6f),
            floatArrayOf(0f, 1f, 0f),
        )
        return b.build(null, floatArrayOf(1f, 1f, 1f))
    }

    /** Downward-pointing cone that bobs above a circled spot: "look here". */
    fun pinCone(radius: Float = 0.035f, height: Float = 0.09f, seg: Int = 24): Mesh {
        val b = Builder()
        for (i in 0 until seg) {
            val a0 = 2 * PI * i / seg; val a1 = 2 * PI * (i + 1) / seg
            val p0 = floatArrayOf(radius * cos(a0).toFloat(), height, radius * sin(a0).toFloat())
            val p1 = floatArrayOf(radius * cos(a1).toFloat(), height, radius * sin(a1).toFloat())
            val mid = (a0 + a1) / 2
            b.tri(floatArrayOf(0f, 0f, 0f), p1, p0, floatArrayOf(cos(mid).toFloat() * 0.9f, -0.4f, sin(mid).toFloat() * 0.9f))
            b.tri(floatArrayOf(0f, height, 0f), p0, p1, floatArrayOf(0f, 1f, 0f))
        }
        return b.build(null, floatArrayOf(1f, 1f, 1f), Material(specular = 0.5f, shininess = 30f))
    }

    /** Soft contact shadow on the floor under the robot. */
    fun shadow(): Mesh = annulus(0f, 0.26f, 0.001f, seg = 48).build(null, floatArrayOf(0f, 0f, 0f))

    /** Ring lying on the floor, used to show where a real robot was anchored. */
    fun floorRing(inner: Float, outer: Float, color: FloatArray, seg: Int = 64): Mesh =
        annulus(inner, outer, 0.002f, seg = seg).build(null, color)

    fun powerbot(): List<Mesh> {
        val frontArc = PI / 2 // +Z
        return listOf(
            // Lower body and skirt.
            cylinder(0f, 0f, 0.168f, 0.012f, 0.045f, top = false, bottom = true).build(null, rgb(0x1B1E21), SATIN),
            // Brushed silver rim: vertical band plus rounded shoulder up to the top.
            cylinder(0f, 0f, 0.18f, 0.045f, 0.075f, top = false, bottom = false).build(null, rgb(0xB4B9BE), METAL),
            coneBand(0.18f, 0.075f, 0.165f, 0.088f).build(null, rgb(0xC2C7CC), METAL),
            annulus(0.12f, 0.165f, 0.088f).build(null, rgb(0xB9BEC3), METAL),
            // Glossy black top.
            cylinder(0f, 0f, 0.12f, 0.086f, 0.091f, top = true, bottom = false).build(null, rgb(0x0F1113), GLOSS),
            // Raised plate in the middle.
            box(-0.085f, 0.085f, 0.091f, 0.101f, -0.07f, 0.04f).build(null, rgb(0x17191C), SATIN),
            // Front bumper, rubber.
            cylinder(0f, 0f, 0.184f, 0.018f, 0.07f, top = false, bottom = false, seg = 32, from = frontArc - 1.1, to = frontArc + 1.1)
                .build(RobotPart.BUMPER, rgb(0x0E0F11), MATTE),
            // Touch buttons.
            annulus(0.008f, 0.0115f, 0.0915f, -0.04f, 0.085f, 24).build(null, rgb(0xE6E9EC), MATTE),
            annulus(0.008f, 0.0115f, 0.0915f, 0f, 0.085f, 24).build(null, rgb(0xE6E9EC), MATTE),
            annulus(0.008f, 0.0115f, 0.0915f, 0.04f, 0.085f, 24).build(null, rgb(0xE6E9EC), MATTE),
            // Cyclone dust bin with grey band, standing at the back.
            box(-0.082f, 0.082f, 0.088f, 0.118f, -0.172f, -0.066f).build(null, rgb(0x8D9399), SATIN),
            box(-0.078f, 0.078f, 0.118f, 0.165f, -0.168f, -0.07f).build(RobotPart.DUSTBIN, rgb(0x0B0C0E), GLOSS),
            box(-0.012f, 0.012f, 0.150f, 0.166f, -0.078f, -0.070f).build(RobotPart.NAV_CAMERA, rgb(0x2A3A48), GLOSS),
            box(0.02f, 0.07f, 0.1655f, 0.167f, -0.16f, -0.12f).build(RobotPart.FILTER, rgb(0x1A1C1F), SATIN),
            // Underside: front brush, large drive wheels, rear caster, cliff sensors.
            box(-0.12f, 0.12f, 0.003f, 0.012f, 0.06f, 0.11f).build(RobotPart.MAIN_BRUSH, rgb(0x8A8F94), SATIN),
            cylinder(-0.135f, 0f, 0.035f, 0f, 0.012f, top = false, bottom = true, seg = 24).build(RobotPart.LEFT_WHEEL, rgb(0x111417), MATTE),
            cylinder(0.135f, 0f, 0.035f, 0f, 0.012f, top = false, bottom = true, seg = 24).build(RobotPart.RIGHT_WHEEL, rgb(0x111417), MATTE),
            cylinder(0f, -0.13f, 0.016f, 0f, 0.012f, top = false, bottom = true, seg = 20).build(RobotPart.CASTER_WHEEL, rgb(0x111417), MATTE),
            box(-0.03f, 0.03f, 0.004f, 0.012f, 0.15f, 0.166f).build(RobotPart.CLIFF_SENSORS, rgb(0x3A4651), GLOSS),
        )
    }
}

/**
 * Lit mesh shader: ambient + diffuse + Blinn-Phong highlight, scaled by ARCore's estimate of
 * the room's brightness so the model sits in the scene. Brushed metal gets a fine radial grain.
 * Mode 1 draws the soft floor shadow instead.
 */
internal class MeshProgram {
    /** Real-scene depth for occlusion, when the phone supports it. */
    var depth: DepthOcclusion? = null
    private val IDENTITY = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }
    private var program = 0
    private var aPos = 0
    private var aNormal = 0
    private val u = HashMap<String, Int>()

    fun create() {
        program = compileProgram(
            """
            uniform mat4 u_Mvp;
            uniform mat4 u_Model;
            uniform mat4 u_View;
            attribute vec4 a_Position;
            attribute vec3 a_Normal;
            varying vec3 v_Normal;
            varying vec3 v_World;
            varying vec3 v_Local;
            varying float v_ViewZ;
            void main() {
                v_Normal = normalize((u_Model * vec4(a_Normal, 0.0)).xyz);
                v_World = (u_Model * a_Position).xyz;
                v_Local = a_Position.xyz;
                v_ViewZ = -(u_View * u_Model * a_Position).z;
                gl_Position = u_Mvp * a_Position;
            }
            """.trimIndent(),
            """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform vec4 u_Color;
            uniform vec3 u_Eye;
            uniform float u_Light;
            uniform float u_Specular;
            uniform float u_Shininess;
            uniform float u_Brushed;
            uniform float u_Mode;
            uniform sampler2D u_Depth;
            uniform mat3 u_DepthUv;
            uniform float u_UseDepth;
            uniform vec2 u_Viewport;
            varying vec3 v_Normal;
            varying vec3 v_World;
            varying vec3 v_Local;
            varying float v_ViewZ;

            // How much of this fragment is in front of the real scene (1) or behind it (0).
            float visibility() {
                if (u_UseDepth < 0.5) return 1.0;
                vec2 ndc = gl_FragCoord.xy / u_Viewport * 2.0 - 1.0;
                vec2 uv = (u_DepthUv * vec3(ndc, 1.0)).xy;
                vec2 t = texture2D(u_Depth, uv).rg;
                float realM = dot(t, vec2(255.0, 256.0 * 255.0)) / 1000.0;
                if (realM <= 0.0) return 1.0;
                // 3 cm of slack so drawings lying on the floor do not flicker with depth noise.
                return clamp((realM - v_ViewZ + 0.03) / 0.06 + 1.0, 0.0, 1.0);
            }

            void main() {
                float vis = visibility();
                if (u_Mode > 1.5) {
                    gl_FragColor = vec4(u_Color.rgb, u_Color.a * vis);
                    return;
                }
                if (u_Mode > 0.5) {
                    float d = length(v_Local.xz) / 0.26;
                    float a = 0.55 * (1.0 - smoothstep(0.55, 1.0, d));
                    gl_FragColor = vec4(0.0, 0.0, 0.0, a * u_Color.a * vis);
                    return;
                }
                if (vis < 0.5) discard;
                vec3 n = normalize(v_Normal);
                vec3 l = normalize(vec3(0.35, 1.0, 0.45));
                vec3 v = normalize(u_Eye - v_World);
                vec3 h = normalize(l + v);
                vec3 base = u_Color.rgb;
                if (u_Brushed > 0.5) {
                    float ang = atan(v_Local.z, v_Local.x);
                    float grain = fract(sin(floor(ang * 900.0) * 12.9898) * 43758.5453);
                    base *= 0.92 + 0.12 * grain;
                }
                float diff = max(dot(n, l), 0.0);
                float spec = pow(max(dot(n, h), 0.0), u_Shininess) * u_Specular;
                vec3 color = base * (0.38 + 0.62 * diff) * u_Light + vec3(spec) * u_Light;
                gl_FragColor = vec4(color, u_Color.a);
            }
            """.trimIndent(),
        )
        aPos = GLES20.glGetAttribLocation(program, "a_Position")
        aNormal = GLES20.glGetAttribLocation(program, "a_Normal")
        listOf("u_Mvp", "u_Model", "u_View", "u_Color", "u_Eye", "u_Light", "u_Specular", "u_Shininess", "u_Brushed", "u_Mode",
            "u_Depth", "u_DepthUv", "u_UseDepth", "u_Viewport")
            .forEach { u[it] = GLES20.glGetUniformLocation(program, it) }
    }

    fun draw(
        mesh: Mesh, mvp: FloatArray, model: FloatArray, color: FloatArray, alpha: Float,
        eye: FloatArray = floatArrayOf(0f, 0f, 0f), light: Float = 1f, shadow: Boolean = false, flat: Boolean = false,
        view: FloatArray? = null,
    ) {
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(u.getValue("u_Mvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(u.getValue("u_Model"), 1, false, model, 0)
        GLES20.glUniform4f(u.getValue("u_Color"), color[0], color[1], color[2], alpha)
        GLES20.glUniform3f(u.getValue("u_Eye"), eye[0], eye[1], eye[2])
        GLES20.glUniform1f(u.getValue("u_Light"), light)
        GLES20.glUniform1f(u.getValue("u_Specular"), mesh.material.specular)
        GLES20.glUniform1f(u.getValue("u_Shininess"), mesh.material.shininess)
        GLES20.glUniform1f(u.getValue("u_Brushed"), if (mesh.material.brushed) 1f else 0f)
        GLES20.glUniform1f(u.getValue("u_Mode"), if (flat) 2f else if (shadow) 1f else 0f)
        val d = depth
        if (view != null && d != null && d.available) {
            GLES20.glUniformMatrix4fv(u.getValue("u_View"), 1, false, view, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, d.textureId)
            GLES20.glUniform1i(u.getValue("u_Depth"), 1)
            GLES20.glUniformMatrix3fv(u.getValue("u_DepthUv"), 1, false, d.uvTransform, 0)
            GLES20.glUniform2f(u.getValue("u_Viewport"), d.viewportW.toFloat(), d.viewportH.toFloat())
            GLES20.glUniform1f(u.getValue("u_UseDepth"), 1f)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        } else {
            GLES20.glUniformMatrix4fv(u.getValue("u_View"), 1, false, IDENTITY, 0)
            GLES20.glUniform1f(u.getValue("u_UseDepth"), 0f)
        }
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, mesh.positions)
        GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, 0, mesh.normals)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aNormal)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, mesh.vertexCount)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aNormal)
    }
}

/**
 * The phone's live depth map (ARCore Depth API) as a texture, so the robot, its path and the
 * expert's drawings are hidden behind real objects that are in front of them.
 */
internal class DepthOcclusion {
    var textureId = 0
        private set
    @Volatile var available = false
        private set
    val uvTransform = FloatArray(9)
    var viewportW = 1
        private set
    var viewportH = 1
        private set
    private var packed: java.nio.ByteBuffer? = null

    fun create() {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        available = false
    }

    fun viewport(w: Int, h: Int) { viewportW = w; viewportH = h }

    fun update(frame: com.google.ar.core.Frame, session: com.google.ar.core.Session) {
        if (textureId == 0 || session.config.depthMode == com.google.ar.core.Config.DepthMode.DISABLED) return
        val image = try {
            frame.acquireDepthImage16Bits()
        } catch (e: com.google.ar.core.exceptions.NotYetAvailableException) {
            return
        } catch (e: Exception) {
            return
        }
        image.use { img ->
            val plane = img.planes[0]
            val w = img.width
            val h = img.height
            val src = plane.buffer
            val data = if (plane.rowStride == w * 2) src else {
                val out = packed?.takeIf { it.capacity() >= w * h * 2 }
                    ?: java.nio.ByteBuffer.allocateDirect(w * h * 2).also { packed = it }
                out.clear()
                for (row in 0 until h) {
                    src.position(row * plane.rowStride)
                    val slice = src.slice()
                    slice.limit(w * 2)
                    out.put(slice)
                }
                out.flip()
                out
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, android.opengl.GLES30.GL_RG8, w, h, 0,
                android.opengl.GLES30.GL_RG, GLES20.GL_UNSIGNED_BYTE, data,
            )
        }
        // Map screen NDC to depth-image UV the same way the camera image is mapped.
        val basis = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f)
        val t = FloatArray(6)
        frame.transformCoordinates2d(
            com.google.ar.core.Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, basis,
            com.google.ar.core.Coordinates2d.TEXTURE_NORMALIZED, t,
        )
        uvTransform[0] = t[2] - t[0]; uvTransform[1] = t[3] - t[1]; uvTransform[2] = 0f
        uvTransform[3] = t[4] - t[0]; uvTransform[4] = t[5] - t[1]; uvTransform[5] = 0f
        uvTransform[6] = t[0]; uvTransform[7] = t[1]; uvTransform[8] = 1f
        available = true
    }
}
