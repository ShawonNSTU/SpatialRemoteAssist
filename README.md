# SpatialRemoteAssist

Proof of concept for **SmartThings AR Care**: remote diagnosis of a SmartThings robot vacuum in augmented reality, on Android phones and tablets.

The owner points a phone at the robot. The app reads the robot's live data from SmartThings, works out the likely fault, highlights the part on the robot in AR, and walks the owner through the fix step by step. The robot itself confirms the fix with a self-test. If that fails, a Samsung expert joins a live session from a tablet. The expert sees the same robot data, places marks that show up on the owner's AR view, and can run checks on the robot remotely.

## Screens

| Technician home | AR diagnosis (live session) | Guided fix |
| --- | --- | --- |
| ![](docs/screenshots/1-home.png) | ![](docs/screenshots/2-ar-session.png) | ![](docs/screenshots/3-guided-fix.png) |

| Stuck-spot replay | Expert: join | Tablet guide screen |
| --- | --- | --- |
| ![](docs/screenshots/4-replay.png) | ![](docs/screenshots/6-expert-home.png) | ![](docs/screenshots/5-tablet-guide-screen.png) |

| Technician: step from the expert | Expert: confirm the step | Expert offline: technician waits |
|---|---|---|
| ![](docs/screenshots/7-technician-step-offer.png) | ![](docs/screenshots/8-expert-confirms-step.png) | ![](docs/screenshots/10-technician-waits-for-expert.png) |

These are rendered on a computer by the screenshot tests (`ScreenshotTest`). There is no camera there, so the AR screen shows its loading state where the live camera and 3D robot appear on a phone. Regenerate them with:
`./gradlew :app:testOwnerDebugUnitTest :app:testExpertDebugUnitTest --tests '*ScreenshotTest*' -Proborazzi.record=true` (output in `app/build/screens`).

Design: dark glass panels over soft teal and blue glows, teal-to-blue gradient actions, Manrope type (SIL Open Font License, `licenses/Manrope-OFL.txt`), animated gauges, pulsing live indicators, and a full-screen AR camera with floating controls.

## Two apps

The build makes two APKs from one code base:

| App | For | Does |
| --- | --- | --- |
| **BSG XR Assist** (`app-owner-debug.apk`) | The hotel technician's phone | Pick the robot's simulated issue, AR diagnosis, guided fix, **Request Expert Assistance**, live AR video to the expert, and the end-of-session resolution note. A tablet can join as a large guide screen. |
| **BSG XR Expert** (`app-expert-debug.apk`) | The remote expert's tablet | Joins with the 6-digit code. Watches the technician's live AR video and talks to them. Draws circles, arrows and freehand lines that are pinned in the technician's room. Runs checks on the robot and receives the resolution note. |

Both can be installed side by side on one device.

## The hotel story (the demo)

A hotel robot vacuum stops while cleaning. The technician shares live AR video with a remote expert. The expert spots an object in the robot's path, circles it on the video, and guides the technician to clear it and restart the robot.

| Step | Technician (BSG XR Assist) | Expert (BSG XR Expert) |
| --- | --- | --- |
| 1 | Pick the simulated issue **"Stopped: object in its path"** (the default) | |
| 2 | **Diagnose in AR**, then tap the floor where the robot is. The POWERbot appears with a live status tag above it, its front bumper pulsing red and its planned path glowing red on the floor | |
| 3 | **Request Expert Assistance**. The screen shows a code, e.g. `Code 482913 · 192.168.1.23` | Enter the code and tap **Join session**. Live AR video and voice start (mics start muted; tap to talk) |
| 4 | Hold the phone toward the area in front of the robot | Pick **Circle** and drag from the object outwards. Use **Arrow** or **Pen** to show the steps |
| 5 | The circle appears **pinned to the real floor** with a bobbing marker above it. It stays in place as the phone moves | The pinned circle appears in the video too |
| 6 | **Start guided fix**: inspect the area, then remove the object | Watches; **Undo** or **Clear** drawings |
| 7 | **Restart the robot**. The robot clears its error, the path turns green and the 3D robot **drives its route** | Sees the robot drive off in the live video |
| 8 | **End session**. The resolution note is written automatically from the session (timeline, cause, outcome, AR snapshot). Add a line, then **Save** or **Save & share** | Receives the saved note |

Saved notes are under **Service reports** on the technician's home screen.

**Tip for a convincing demo:** put a real cable or sock on the floor about 40–50 cm from where you'll place the robot, and place the robot so the object lies on its red path, between the robot and you. The robot faces the camera when placed.

## Spatial AR

The PoC anchors everything in the real room with ARCore, not on the screen:

- **Scan floor, then scan robot.** While searching, the floor appears as a dot grid as ARCore finds it (step 1, with progress), then the depth points standing up from the floor light up as a sweeping point cloud while the robot is found (step 2).
- **Product 3D guidance (Filament).** Every step of every procedure is animated in 3D: a realistic hand presses the dustbin button, lifts the bin out, opens it, empties it, detaches the cyclone unit, clicks the bin back in, reaches under the tilted robot for the emergency switch, turns the robot over, and so on. The animations are generated from `RepairProcedures` by `tools/guidance` (Blender) into one glTF asset, and the app plays them with Google's Filament engine on a transparent layer over the AR camera view, using the AR renderer's exact camera every frame: on the real robot only see-through ghost parts, the hand and effects; beside it the full 3D model acting the step out (steps done with the part in the hands play there only). The expert's video includes the 3D layer. If Filament can't start on a device, the AR view's own guides are used.
- **Expert-led, step-by-step AR guidance (the core of remote assistance).** The expert leads; the technician has no "Next" of their own. (1) The expert marks the issue on the live video. (2) From **Guide the technician** they send one step at a time. (3) The technician gets "Expert asks you to: …" with **Not now** / **Accept**. (4) Once accepted, the AR plays that step on the robot. (5) The technician answers **Done** or **Need help**. (6) The expert taps **Confirm step** (or **Repeat step**); steps the robot can check itself (self-test, restart) are confirmed by the robot's own result. (7) The expert sends the next step. Both sides see the same procedure, step list, status and log.
  - *One source of truth.* The guidance state lives in the session host (the technician's phone, or the relay). Every command carries an id and the push it answers; the host stamps and applies it, then echoes it to every device, the sender included. Retries reuse the id, so a double tap or a resend applies at most once; an answer to an older push is refused; a version number goes up with every accepted change. A device that (re)joins gets the full state at once. Every change goes into the session log and the resolution report.
  - *If the expert drops out* (screen off, bad network), the technician sees "Waiting for the expert to reconnect… the steps continue when they're back"; anything they finished meanwhile is kept. The expert's app reconnects by itself (1, 2, 4, 8 s… backoff, and at once when the screen comes back on), rejoins with the same identity, receives the current state and restarts the live video; the screen stays on during a session.
  Every procedure follows Samsung's POWERbot VR7000 user manual step for step, and each step shows its source (`RepairProcedures`, checked by `ProcedureAccuracyTest`). Each step's movements are acted out in AR at their exact points on the robot (an animated hand, see-through parts lifting out or clicking in, arrows and ripples); steps done with the part in the hands play on the 3D model beside the robot. Without an expert in the session the technician can still start a guided fix on their own.
- **The real robot stays clear.** Only a thin line traces the edge of its lid (the real VR7000's D shape: round back, straight front; 34.1 x 34.9 x 9.7 cm), and the part to work on gets a ring, a bobbing arrow and a callout placed beside it.
- **3D demonstrator beside the robot.** During a guided fix the robot's 3D model stands 45 cm to the side facing the technician and acts out the step (the part lifts out, pushes in, wipes; the robot turns over), so hands work on the real robot while eyes can check the model. See `docs/screenshots/powerbot-vr7000-model.png`.
- **Stays put.** The placement is a world anchor that only moves for a real, consistent change (`AnchorStabilizer`): jittery estimates from the marker, the learned lid or depth never shake it. `StabilityTest` walks a shaking camera round a locked robot and checks the outline and labels stay on it; labels are pinned to their points without smoothing lag.
- **Record for support.** A button on the AR screen saves 20 s of camera images, depth, camera pose and lens to a zip and shares it. `SupportReplayTest` replays any recording (`SRA_RECORDING=/path/file.zip ./gradlew :core:test --tests '*SupportReplayTest*'`) through the app's AR logic and draws the result on the frames (`core/build/replay/contact.png`); without one it uses a synthetic recording. See `docs/screenshots/replay-contact-sheet.png`.
- **Learns the robot's lid (no marker).** The first time, the technician looks down at the robot, taps its middle, fits the outline and presses Lock. The app crops the lid out of the camera image and adds it to ARCore's image tracking (Augmented Images), and measures how the front relates to the photo. From then on the robot is recognised by image matching from any angle and locks with its front known. "Re-learn" on the home screen forgets it. While searching, a diagnostics line shows depth points, floor, and why detection missed.
- **Printed marker lock.** Print `docs/marker/BSG-XR-robot-marker.pdf` at 100% (the marker is 8 cm), stick it flat in the middle of the lid with the arrow towards the robot's front. ARCore Augmented Images recognises it in about a second and gives the robot's exact position and facing; the AR fit follows the marker as you walk around. "Print marker" on the home screen (and the share button while searching) shares the PDF from the app.
- **Finds the robot by itself.** The app knows which robot it is serving (from the device profile: a Samsung POWERbot, 36 cm across, top 9 cm high, dust-bin turret at the back). On phones with ARCore depth it turns the depth map into a 3D point cloud a few times a second and looks for the one object of that size whose top sits at that height above the floor (`RobotFinder` in `core`). A circle fit finds the centre even when half the robot is out of view, and the raised turret tells front from back. Three agreeing detections place the AR fit, so a passing chair never does. There's no floor scan, no tap, no marker and no trained model. If the turret is hidden, it asks for one two-finger twist.
- **Stays on the robot.** After placement it keeps checking a couple of times a second and glides the fit back if tracking drifted. The anchor is re-attached to the floor plane, and its pose is low-pass filtered so ARCore's small corrections don't show as shaking. Labels are smoothed, kept off the panels, limited to the important few and stick to their side.
- **Fallback.** Phones without depth (or when detection can't see the robot after a few seconds) use "tap the robot's top", then drag/twist to fit and Lock. The **AR mode** switch on the home screen also offers a full 3D model for demos without the robot.
- **Expert sees exactly the technician's screen.** The composed AR view (camera, 3D, labels) is streamed, sized without cropping on the tablet, and every expert drawing is cast from the camera pose of the frame they drew on.

- **World anchors on real surfaces.** An expert drawing is cast from the camera pose of the exact video frame the expert saw. It's tested against ARCore's model of the room: floor, tables and walls (horizontal and vertical planes), depth points on any object when the phone supports the Depth API, and feature points. An ARCore **Anchor** is created where it lands, and ARCore keeps refining it as tracking improves, so the mark stays put as the technician walks around.
- **Aligned to the surface.** Each anchor's +Y is the surface normal, so a circle lies flat on the floor, on a table or upright on a wall, and the "look here" marker stands off the surface.
- **No robot needed for marking.** Drawings work before the robot is placed. If nothing is recognised under a drawing, it falls back to the floor under the robot; if that isn't there either, the technician is asked to scan the area.
- **Depth occlusion.** In 3D-model mode, on phones with ARCore depth, real objects in front hide the virtual robot and its path. Guides drawn on the real robot and the expert's drawings are not occluded (depth noise at that distance made them flicker).
- **Shared spatial session.** Drawings are stored in their anchor's frame and shared through the session (undo, clear, resolution note); the expert sees them pinned in the live video.

## What's in the POC

| Feature | Where |
| --- | --- |
| Expert drawings pinned in the room: each point of a circle, arrow or pen line is cast from the camera pose of the exact video frame the expert saw, onto the robot's top or the floor. Drawn as glowing bands with a bobbing marker; included in the video | `core/.../ar/Sketching.kt`, `app/.../ar/ArRenderer.kt` |
| Planned path and restart: the robot's route glows on the floor (red when blocked); after the approved restart the 3D robot drives it | `core/.../ar/RobotPath.kt` |
| Auto resolution note: timeline of the session, cause and outcome, plus an AR snapshot; saved, shared via the share sheet, and sent to the expert | `core/.../session/Reports.kt`, `app/.../report` |
| AR diagnosis: a 3D Samsung POWERbot is placed on the real floor with a soft shadow and lighting that follows the room. Parts are labelled, the faulty one pulses red, and faults underneath are shown too | `app/.../ar`, `ui/ArDiagnosisScreen.kt` |
| Guided fix: step-by-step repair with AR cues; the 3D robot turns over when the owner flips it; finishes with a self-test run on the robot; after two failed tests it offers an expert | `core/.../guide/GuidedFix.kt` |
| Live AR video to the expert: WebRTC video of the rendered AR view plus voice (starts muted). The AR labels go over a data channel and are drawn on the expert's video. Expert taps become marks on the robot | `app/.../call/LiveCall.kt`, `ui/LiveVideoPanel.kt` |
| AI likely causes: error code, motor currents, suction, sensors and the sound check combined into ranked causes | `core/.../diagnosis/DiagnosisEngine.kt` |
| Sound check: classifies the motor sound (FFT) as normal, grinding (tangle) or whine (bearing wear) | `core/.../sound/SoundAnalyzer.kt` |
| Stuck-spot replay: stuck events grouped into spots on a floor map, with advice and one-tap no-go zones | `core/.../replay`, `ui/ReplayScreen.kt` |
| Sessions with no server: the session runs inside the owner app; other devices find it on the Wi-Fi (mDNS) by code | `app/.../net/LocalSession.kt`, `core/.../session/Relay.kt` |
| Virtual robot: a simulated POWERbot that speaks the SmartThings REST API | `core/.../virtual` |

## Modules

```
core/   Pure Kotlin (JVM). Device model, SmartThings gateway, virtual robot, diagnosis,
        guided fix, sound check, stuck spots, AR maths, session protocol and room logic.
relay/  Optional Ktor server with the same room logic, for a truly remote expert over the internet.
app/    Android apps (owner and expert flavours): Kotlin, Jetpack Compose, ARCore, WebRTC.
```

## The virtual robot (no robot onboarded yet)

The robot vacuum (a Samsung POWERbot) isn't onboarded to SmartThings yet, so the app runs against a **virtual robot** by default. It is built to be indistinguishable from the real one as far as the app is concerned:

- `VirtualSmartThingsBackend` answers the same endpoints as `api.smartthings.com`: `GET /v1/devices/{id}`, `/status`, `/health` and `POST /commands`. It returns the same JSON shapes (`components → main → capability → attribute → {value, timestamp}`), adds 80–220 ms of network latency, and returns 404 and 422 errors the way the real API does.
- The app talks to it through the **same** `SmartThingsRobotGateway` it uses for the real cloud. Only the HTTP transport is swapped.
- The simulated robot behaves physically: the battery drains while cleaning and charges on the dock, parts wear, telemetry has noise, a fault develops during cleaning and raises its error code, and commands take time (a 3 s self-test, a 6 s firmware update). The robot refuses to clean while jammed and refuses to clear an error whose cause is still there.
- Physical actions the owner performs, such as cutting hair off the brush, go to the virtual robot through `PhysicalWorld`. With the real robot this is a no-op, because the owner's hands do the work.
- In AR, a 3D POWERbot model, sized from photos of the real robot, is placed on the real floor where you tap.
- The sound check uses synthesised robot audio in virtual mode and the microphone in real mode.

The demo starts with the robot stopped on **Error C12, main brush jammed**, as in the concept. Other scenarios are available through `VirtualFault`: wheel hair, navigation camera blocked, filter clogged and dirty cliff sensors.

### Switching to the real robot

1. Create a SmartThings personal access token with device read and execute scopes.
2. Put these in `~/.gradle/gradle.properties`, so the token never lands in git:
   ```properties
   sra.deviceMode=smartthings
   sra.smartthingsToken=<token>
   sra.deviceId=<robot device id>
   ```
3. Map the robot's own capabilities in `core/.../smartthings/SmartThings.kt` (`Capabilities` and `parseSnapshot`).
   - `battery` and `robotCleanerMovement` are standard SmartThings capabilities and work as is.
   - The diagnostic fields (motor currents, wear, map history, self-test) are under `sra.*` names. Check what the onboarded robot actually exposes and map it here. Nothing else in the app needs to change.

## Running the demo (only the two APKs, no computer)

Install **BSG XR Assist** on an ARCore phone and **BSG XR Expert** on a tablet, and put both on the same Wi-Fi. If the venue Wi-Fi blocks devices from seeing each other, turn on the phone's hotspot and connect the tablet to it. Then follow the hotel story above.

If the tablet can't find the session, tap **Can't find the session? Enter its address** and type the address the phone shows.

### Building

Requirements: JDK 17+, Android SDK 36.

```bash
./gradlew :app:assembleOwnerDebug :app:assembleExpertDebug
# app/build/outputs/apk/owner/debug/app-owner-debug.apk
# app/build/outputs/apk/expert/debug/app-expert-debug.apk
```

The APKs contain 64-bit ARM code only (`arm64-v8a`), which every ARCore device has. Remove `abiFilters` in `app/build.gradle.kts` to run on an x86 emulator.

### Truly remote expert (optional)

Host the relay (`./gradlew :relay:run`, or deploy it to any server on port 8080) and build with `sra.relayUrl=wss://your-host`. Sessions then go through it instead of the local Wi-Fi. Across different networks, video also needs a TURN server, which is not set up yet.

## Tests

```bash
./gradlew test :app:lintOwnerDebug :app:lintExpertDebug
```

- **core (33 tests):** the hotel story (obstacle diagnosis, clear-and-restart, restart refused while blocked, choosing scenarios, circles and arrows pinned to the floor and robot, an upright circle on a wall and arrow tips landing on real objects, sharing and undoing drawings, the resolution note); the virtual robot's REST shapes and behaviour, diagnosis for every fault, the sound classifier, a full guided fix on the virtual robot, the escalate-to-expert path, AR projection and flip maths, turning a tap on the video into a spot on the robot, stuck-spot clustering, and the session protocol.
- **relay (3 tests):** rooms, broadcast, the relay overriding a spoofed sender, state sync for late joiners, and rejecting connections that don't join first.
- **app (6 tests, run for both apps):** the real-mode SmartThings transport against a mock server; phone, tablet and expert linked through the session hosted inside the owner app; unknown codes refused; video-call signals delivered only to the addressed device; the cloud relay path; the AR flip display; and the POWERbot model's dimensions.

What isn't covered by automated tests: the ARCore camera, hit tests, anchors and depth occlusion, the WebRTC video and voice, and finding sessions on Wi-Fi. That code compiles and passes lint, but it needs a run on real devices.

## Next steps

- First run on real devices: check tracking, video quality and latency, and finding sessions on the venue Wi-Fi.
- Replace the procedural POWERbot model with Samsung's own 3D model when available (the renderer already takes coloured meshes per part).
- Onboard the POWERbot to SmartThings and map its real capabilities; tune the sound check on real recordings.
- For a truly remote expert: host the relay and add a TURN server.
