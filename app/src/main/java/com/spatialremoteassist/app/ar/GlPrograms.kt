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

/** A flat-coloured triangle mesh in robot coordinates (metres). */
internal class Mesh(val part: RobotPart?, val color: FloatArray, positions: FloatArray, normals: FloatArray) {
    val vertexCount = positions.size / 3
    val positions: FloatBuffer = floatBuffer(positions)
    val normals: FloatBuffer = floatBuffer(normals)
}

/** Builds the virtual robot's geometry from simple solids. */
internal object RobotGeometry {
    private fun rgb(hex: Long) = floatArrayOf(((hex shr 16) and 0xFF) / 255f, ((hex shr 8) and 0xFF) / 255f, (hex and 0xFF) / 255f)

    private class Builder {
        val p = ArrayList<Float>()
        val n = ArrayList<Float>()
        fun tri(a: FloatArray, b: FloatArray, c: FloatArray, normal: FloatArray) {
            for (v in listOf(a, b, c)) { p += v.toList(); n += normal.toList() }
        }
        fun quad(a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray, normal: FloatArray) {
            tri(a, b, c, normal); tri(a, c, d, normal)
        }
        fun build(part: RobotPart?, color: FloatArray) = Mesh(part, color, p.toFloatArray(), n.toFloatArray())
    }

    private fun cylinder(cx: Float, cz: Float, r: Float, y0: Float, y1: Float, top: Boolean, bottom: Boolean, seg: Int = 48): Builder {
        val b = Builder()
        for (i in 0 until seg) {
            val a0 = 2 * PI * i / seg; val a1 = 2 * PI * (i + 1) / seg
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

    /** Ring lying on the floor, used to show where a real robot was anchored. */
    fun floorRing(inner: Float, outer: Float, color: FloatArray, seg: Int = 64): Mesh {
        val b = Builder()
        val up = floatArrayOf(0f, 1f, 0f)
        for (i in 0 until seg) {
            val a0 = 2 * PI * i / seg; val a1 = 2 * PI * (i + 1) / seg
            fun pt(r: Float, a: Double) = floatArrayOf(r * cos(a).toFloat(), 0.002f, r * sin(a).toFloat())
            b.quad(pt(inner, a0), pt(inner, a1), pt(outer, a1), pt(outer, a0), up)
        }
        return b.build(null, color)
    }

    fun virtualRobot(): List<Mesh> = listOf(
        cylinder(0f, 0f, 0.17f, 0.012f, 0.092f, top = true, bottom = false).build(null, rgb(0xE9ECEF)),
        cylinder(0f, 0f, 0.17f, 0.010f, 0.012f, top = false, bottom = true).build(null, rgb(0x23282D)),
        cylinder(0f, 0.04f, 0.045f, 0.092f, 0.115f, top = true, bottom = false).build(RobotPart.LIDAR, rgb(0x2A3036)),
        box(-0.07f, 0.07f, 0.092f, 0.094f, -0.13f, -0.04f).build(RobotPart.DUSTBIN, rgb(0xCED4DA)),
        box(-0.09f, 0.09f, 0.002f, 0.010f, -0.045f, 0.005f).build(RobotPart.MAIN_BRUSH, rgb(0x8A8F94)),
        box(-0.145f, -0.115f, 0.0f, 0.04f, -0.035f, 0.035f).build(RobotPart.LEFT_WHEEL, rgb(0x111417)),
        box(0.115f, 0.145f, 0.0f, 0.04f, -0.035f, 0.035f).build(RobotPart.RIGHT_WHEEL, rgb(0x111417)),
        cylinder(0f, 0.12f, 0.015f, 0.0f, 0.010f, top = false, bottom = true, seg = 20).build(RobotPart.CASTER_WHEEL, rgb(0x111417)),
        cylinder(0.12f, 0.10f, 0.04f, 0.004f, 0.008f, top = false, bottom = true, seg = 24).build(RobotPart.SIDE_BRUSH, rgb(0x5A6066)),
        box(-0.03f, 0.03f, 0.002f, 0.010f, 0.145f, 0.16f).build(RobotPart.CLIFF_SENSORS, rgb(0x3A4651)),
    )
}

/** Simple lit, flat-coloured mesh shader. */
internal class MeshProgram {
    private var program = 0
    private var aPos = 0
    private var aNormal = 0
    private var uMvp = 0
    private var uModel = 0
    private var uColor = 0

    fun create() {
        program = compileProgram(
            """
            uniform mat4 u_Mvp;
            uniform mat4 u_Model;
            attribute vec4 a_Position;
            attribute vec3 a_Normal;
            varying vec3 v_Normal;
            void main() {
                v_Normal = normalize((u_Model * vec4(a_Normal, 0.0)).xyz);
                gl_Position = u_Mvp * a_Position;
            }
            """.trimIndent(),
            """
            precision mediump float;
            uniform vec4 u_Color;
            varying vec3 v_Normal;
            void main() {
                float light = 0.45 + 0.55 * max(dot(normalize(v_Normal), normalize(vec3(0.3, 1.0, 0.4))), 0.0);
                gl_FragColor = vec4(u_Color.rgb * light, u_Color.a);
            }
            """.trimIndent(),
        )
        aPos = GLES20.glGetAttribLocation(program, "a_Position")
        aNormal = GLES20.glGetAttribLocation(program, "a_Normal")
        uMvp = GLES20.glGetUniformLocation(program, "u_Mvp")
        uModel = GLES20.glGetUniformLocation(program, "u_Model")
        uColor = GLES20.glGetUniformLocation(program, "u_Color")
    }

    fun draw(mesh: Mesh, mvp: FloatArray, model: FloatArray, color: FloatArray, alpha: Float) {
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(uModel, 1, false, model, 0)
        GLES20.glUniform4f(uColor, color[0], color[1], color[2], alpha)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, mesh.positions)
        GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, 0, mesh.normals)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aNormal)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, mesh.vertexCount)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aNormal)
    }
}
