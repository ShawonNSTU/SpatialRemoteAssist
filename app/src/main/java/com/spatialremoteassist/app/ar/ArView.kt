package com.spatialremoteassist.app.ar

import android.app.Activity
import android.content.Context
import android.opengl.GLSurfaceView
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.UnavailableException

sealed interface ArAvailability {
    data object Checking : ArAvailability
    data class Ready(val session: Session) : ArAvailability
    data class Unavailable(val reason: String) : ArAvailability
}

/** Creates the ARCore session once the camera permission is granted, installing ARCore if needed. */
@Composable
fun rememberArSession(cameraGranted: Boolean): ArAvailability {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var availability by remember { mutableStateOf<ArAvailability>(ArAvailability.Checking) }
    var installRequested by remember { mutableStateOf(false) }
    var resumeTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumeTick++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(cameraGranted, resumeTick) {
        if (!cameraGranted || availability is ArAvailability.Ready) return@LaunchedEffect
        val activity = context as? Activity ?: return@LaunchedEffect
        availability = try {
            when (ArCoreApk.getInstance().requestInstall(activity, !installRequested)) {
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> { installRequested = true; ArAvailability.Checking }
                ArCoreApk.InstallStatus.INSTALLED -> {
                    val session = Session(context)
                    // The sharpest camera image the GPU path offers at 30 fps (the default is
                    // often 640x480, which looks soft on a tablet and in the expert's video).
                    runCatching {
                        val filter = com.google.ar.core.CameraConfigFilter(session).apply {
                            targetFps = java.util.EnumSet.of(com.google.ar.core.CameraConfig.TargetFps.TARGET_FPS_30)
                            facingDirection = com.google.ar.core.CameraConfig.FacingDirection.BACK
                        }
                        session.getSupportedCameraConfigs(filter)
                            .maxByOrNull { it.textureSize.width * it.textureSize.height }
                            ?.let { session.cameraConfig = it }
                    }
                    session.configure(
                        Config(session).apply {
                            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                            focusMode = Config.FocusMode.AUTO
                            lightEstimationMode = Config.LightEstimationMode.AMBIENT_INTENSITY
                            // Floors and tables for the robot; walls too, so the expert can mark them.
                            planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                            // Depth lets drawings land on any object and real things hide virtual ones.
                            depthMode = if (session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) Config.DepthMode.AUTOMATIC
                            else Config.DepthMode.DISABLED
                            // The printed marker on the robot's lid (docs/marker): 8 cm wide.
                            markerDatabase(context, session)?.let { augmentedImageDatabase = it }
                        },
                    )
                    ArAvailability.Ready(session)
                }
            }
        } catch (e: UnavailableException) {
            ArAvailability.Unavailable("AR isn't supported on this device")
        } catch (e: Exception) {
            ArAvailability.Unavailable(e.message ?: "AR failed to start")
        }
    }

    DisposableEffect(availability) {
        val session = (availability as? ArAvailability.Ready)?.session
        onDispose { session?.close() }
    }
    return availability
}

/** The robot marker image, for ARCore to find; null if it can't be loaded (the app then works without it). */
private fun markerDatabase(context: Context, session: Session): com.google.ar.core.AugmentedImageDatabase? = runCatching {
    val bitmap = context.assets.open("robot_marker.png").use {
        android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 })
    } ?: return null
    com.google.ar.core.AugmentedImageDatabase(session).apply { addImage(MARKER_NAME, bitmap, 0.08f) }
}.onFailure { android.util.Log.w("ArView", "Marker not loaded", it) }.getOrNull()

/** Camera view with the robot drawn in AR. Pauses and resumes with the screen's lifecycle. */
@Composable
fun ArSurface(session: Session, renderer: ArRenderer, modifier: Modifier = Modifier, onView: (GLSurfaceView) -> Unit = {}) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val view = remember {
        GLSurfaceView(context).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(3) // ES 3 for the video frame blit
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            setWillNotDraw(false)
        }
    }
    DisposableEffect(lifecycle, session) {
        fun resume() {
            runCatching { session.resume() }
            view.onResume()
        }
        fun pause() {
            view.onPause()
            runCatching { session.pause() }
        }
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> resume()
                Lifecycle.Event.ON_PAUSE -> pause()
                else -> Unit
            }
        }
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) resume()
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            pause()
        }
    }
    AndroidView(factory = { view.also(onView) }, modifier = modifier)
}

@Suppress("DEPRECATION")
fun displayRotation(context: Context): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) context.display?.rotation ?: 0
    else (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
