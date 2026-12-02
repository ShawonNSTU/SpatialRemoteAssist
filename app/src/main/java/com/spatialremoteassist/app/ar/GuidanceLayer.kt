package com.spatialremoteassist.app.ar

import android.content.Context
import android.graphics.PixelFormat
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceView
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.spatialremoteassist.core.ar.ArMath
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Where each step's clip is in the guidance animation (seconds), per procedure. */
class GuideIndex(json: String) {
    class Clip(val start: Float, val end: Float, val inHand: Boolean)

    val clips: Map<String, List<Clip>> = JSONObject(json).getJSONObject("procedures").let { p ->
        p.keys().asSequence().associateWith { id ->
            val arr = p.getJSONArray(id)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Clip(o.getDouble("start").toFloat(), o.getDouble("end").toFloat(), o.optBoolean("inHand"))
            }
        }
    }

    fun clip(procedureId: String, step: Int): Clip? = clips[procedureId]?.getOrNull(step)

    /** Animation time for a clip that started [elapsedS] seconds ago: plays, holds the end a moment, loops. */
    fun timeIn(clip: Clip, elapsedS: Float): Float {
        val length = (clip.end - clip.start).coerceAtLeast(0.1f)
        val cycle = length + HOLD_S
        val t = elapsedS % cycle
        return clip.start + t.coerceAtMost(length - 0.001f)
    }

    companion object { const val HOLD_S = 1.2f }
}

/** What the AR view sees this frame, handed from the AR renderer (GL thread) to the guidance layer. */
class GuideFrame(
    val view: FloatArray,
    val projection: FloatArray,
    /** The robot's frame on the real robot (upright; the clips carry turning over). */
    val robot: FloatArray,
    /** The 3D model's frame beside the robot. */
    val demo: FloatArray,
    /** ARCore's light estimate (0..1, ~0.5 in a normal room). */
    val light: Float,
)

/**
 * Product-grade repair guidance, rendered with Filament over the AR camera view: the VR7000's
 * animated parts, a realistic skinned hand and effects from one glTF asset (tools/guidance,
 * generated from the same RepairProcedures the app shows). Every frame it uses the AR renderer's
 * exact camera, so the 3D content sits on the real robot.
 *
 * Two instances of the asset play the current step's clip:
 *  - on the real robot: only the see-through ghost parts, the hand and effects (the real robot is
 *    the camera image); hidden for steps done with the part in the hands;
 *  - beside the robot: the full 3D model with its real-looking parts acting the step out.
 */
class GuidanceLayer(private val context: Context) {
    val view: SurfaceView = SurfaceView(context).apply {
        setZOrderMediaOverlay(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
    }

    @Volatile var frame: GuideFrame? = null
    private class Playing(val procedureId: String, val step: Int, val startNs: Long)
    @Volatile private var playing: Playing? = null

    /** False until the engine and asset are ready; the AR renderer draws its own guides meanwhile. */
    @Volatile var ready = false
        private set

    private var engine: Engine? = null
    private var renderer: Renderer? = null
    private var scene: Scene? = null
    private var fView: View? = null
    private var camera: Camera? = null
    private var swapChain: SwapChain? = null
    private var uiHelper: UiHelper? = null
    private var loader: AssetLoader? = null
    private var resources: ResourceLoader? = null
    private var asset: FilamentAsset? = null
    private var onRobot: FilamentInstance? = null
    private var beside: FilamentInstance? = null
    private var index: GuideIndex? = null
    private var sun = 0
    private var cameraEntity = 0
    private var indirect: IndirectLight? = null
    private var running = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            Choreographer.getInstance().postFrameCallback(this)
            runCatching { render(frameTimeNanos) }.onFailure { android.util.Log.w("Guidance", "frame failed", it) }
        }
    }

    /** Plays [step] of [procedureId] from its start (null stops the guidance). */
    fun play(procedureId: String?, step: Int) {
        val p = playing
        if (procedureId == null) { playing = null; return }
        if (p != null && p.procedureId == procedureId && p.step == step) return
        playing = Playing(procedureId, step, System.nanoTime())
    }

    fun inHand(): Boolean = playing?.let { index?.clip(it.procedureId, it.step)?.inHand } == true

    /** Sets everything up (main thread). Returns false if this device can't run it. */
    fun start(): Boolean = runCatching {
        Gltfio.init()
        val e = Engine.create()
        engine = e
        renderer = e.createRenderer().apply {
            clearOptions = clearOptions.apply { clear = true; clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0) }
        }
        val s = e.createScene()
        scene = s
        cameraEntity = EntityManager.get().create()
        camera = e.createCamera(cameraEntity)
        fView = e.createView().apply {
            this.scene = s
            this.camera = this@GuidanceLayer.camera
            blendMode = View.BlendMode.TRANSLUCENT
            antiAliasing = View.AntiAliasing.FXAA
            setShadowingEnabled(true)
        }
        // Room light: a soft key from above plus even ambient light, scaled by ARCore's estimate.
        sun = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.SUN)
            .color(1f, 0.97f, 0.92f).intensity(70_000f).direction(0.3f, -1f, -0.45f).castShadows(true)
            .build(e, sun)
        s.addEntity(sun)
        indirect = IndirectLight.Builder().irradiance(1, floatArrayOf(0.95f, 0.97f, 1f)).intensity(22_000f).build(e)
        s.indirectLight = indirect

        index = GuideIndex(context.assets.open("guidance/guide_index.json").bufferedReader().use { it.readText() })
        val bytes = context.assets.open("guidance/vr7000_guide.glb").use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.flip() }
        val l = AssetLoader(e, UbershaderProvider(e), EntityManager.get())
        loader = l
        val instances = arrayOfNulls<FilamentInstance>(2)
        val a = l.createInstancedAsset(buffer, instances) ?: error("guidance asset didn't load")
        asset = a
        resources = ResourceLoader(e).also { it.loadResources(a) }
        a.releaseSourceData()
        onRobot = instances[0]
        beside = instances[1]
        s.addEntities(a.entities)
        // On the real robot, only ghosts, hand and effects; beside it, everything but the ghosts.
        hide(instances[0]) { it.startsWith("body_") || it.startsWith("part_") }
        hide(instances[1]) { it.startsWith("ghost_") }

        uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).apply {
            isOpaque = false
            renderCallback = object : UiHelper.RendererCallback {
                override fun onNativeWindowChanged(surface: Surface) {
                    swapChain?.let { engine?.destroySwapChain(it) }
                    swapChain = engine?.createSwapChain(surface, com.google.android.filament.SwapChainFlags.CONFIG_TRANSPARENT)
                }
                override fun onDetachedFromSurface() {
                    swapChain?.let { engine?.destroySwapChain(it); engine?.flushAndWait() }
                    swapChain = null
                }
                override fun onResized(width: Int, height: Int) {
                    fView?.viewport = Viewport(0, 0, width, height)
                }
            }
            attachTo(view)
        }
        running = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
        ready = true
        true
    }.onFailure { android.util.Log.w("Guidance", "3D guidance unavailable", it); release() }.getOrDefault(false)

    private fun hide(instance: FilamentInstance?, which: (String) -> Boolean) {
        val a = asset ?: return
        val s = scene ?: return
        instance?.entities?.forEach { ent -> a.getName(ent)?.let { if (which(it)) s.removeEntity(ent) } }
    }

    private val hidden = FloatArray(16) // all zeros: scales the instance away

    private fun render(frameTimeNanos: Long) {
        val e = engine ?: return
        val r = renderer ?: return
        val sc = swapChain ?: return
        val v = fView ?: return
        val f = frame
        val p = playing
        val idx = index
        val tm = e.transformManager
        val clip = if (p != null && idx != null) idx.clip(p.procedureId, p.step) else null
        val show = f != null && clip != null
        onRobot?.let { tm.setTransform(tm.getInstance(it.root), if (show && !clip!!.inHand) f!!.robot else hidden) }
        beside?.let { tm.setTransform(tm.getInstance(it.root), if (show) f!!.demo else hidden) }
        if (show) {
            val t = idx!!.timeIn(clip!!, (System.nanoTime() - p!!.startNs) / 1e9f)
            for (inst in listOfNotNull(onRobot, beside)) {
                val anim = inst.animator
                if (anim.animationCount > 0) {
                    anim.applyAnimation(0, t)
                    anim.updateBoneMatrices()
                }
            }
            val cam = camera!!
            cam.setCustomProjection(DoubleArray(16) { f!!.projection[it].toDouble() }, 0.03, 30.0)
            ArMath.invert(f!!.view)?.let { cam.setModelMatrix(it) }
            indirect?.intensity = 22_000f * (0.6f + 0.8f * f.light.coerceIn(0f, 1f))
        }
        if (r.beginFrame(sc, frameTimeNanos)) {
            r.render(v)
            r.endFrame()
        }
    }

    /** Frees everything (main thread). */
    fun release() {
        running = false
        ready = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        runCatching { uiHelper?.detach() }
        val e = engine ?: return
        runCatching {
            asset?.let { a -> scene?.removeEntities(a.entities); loader?.destroyAsset(a) }
            resources?.destroy()
            loader?.destroy()
            indirect?.let { e.destroyIndirectLight(it) }
            e.destroyEntity(sun)
            fView?.let { e.destroyView(it) }
            scene?.let { e.destroyScene(it) }
            e.destroyCameraComponent(cameraEntity)
            renderer?.let { e.destroyRenderer(it) }
            swapChain?.let { e.destroySwapChain(it) }
            e.destroy()
        }
        engine = null
    }
}
