# SpatialRemoteAssist

Proof of concept for **SmartThings AR Care**: remote diagnosis of a SmartThings robot vacuum in augmented reality, on Android phones and tablets.

The owner points a phone at the robot. The app reads the robot's live data from SmartThings, works out the likely fault, highlights the part on the robot in AR, and walks the owner through the fix step by step. The robot itself confirms the fix with a self-test. If that fails, a Samsung expert joins a live session from a tablet. The expert sees the same robot data, places marks that show up on the owner's AR view, and can run checks on the robot remotely.

## What's in the POC

| Feature | Where |
| --- | --- |
| AR diagnosis: the robot is placed on the real floor, parts are labelled, the faulty one pulses red, and faults underneath the robot are shown too | `app/.../ar`, `ui/ArDiagnosisScreen.kt` |
| Guided fix: step-by-step repair with AR cues; the 3D robot turns over when the owner flips it; finishes with a self-test run on the robot; after two failed tests it offers an expert | `core/.../guide/GuidedFix.kt` |
| AI likely causes: error code, motor currents, suction, sensors and the sound check combined into ranked causes | `core/.../diagnosis/DiagnosisEngine.kt` |
| Sound check: classifies the motor sound (FFT) as normal, grinding (tangle) or whine (bearing wear) | `core/.../sound/SoundAnalyzer.kt` |
| Stuck-spot replay: stuck events grouped into spots on a floor map, with advice and one-tap no-go zones | `core/.../replay`, `ui/ReplayScreen.kt` |
| Live session for phone, tablet and expert: shared marks, repair step, diagnosis, telemetry, chat and expert requests | `core/.../session`, `relay/`, `ui/SessionDashboardScreen.kt` |
| Virtual robot: a simulated Jet Bot that speaks the SmartThings REST API | `core/.../virtual` |

## Modules

```
core/   Pure Kotlin (JVM). Device model, SmartThings gateway, virtual robot, diagnosis,
        guided fix, sound check, stuck spots, AR maths, session protocol. Fully unit-tested.
relay/  Ktor WebSocket relay for live sessions (rooms with 6-digit codes, state sync for late joiners).
app/    Android app: Kotlin, Jetpack Compose, ARCore (OpenGL ES 2 renderer).
```

## The virtual robot (no robot onboarded yet)

The robot vacuum isn't onboarded to SmartThings yet, so the app runs against a **virtual robot** by default. It is built to be indistinguishable from the real one as far as the app is concerned:

- `VirtualSmartThingsBackend` answers the same endpoints as `api.smartthings.com`: `GET /v1/devices/{id}`, `/status`, `/health` and `POST /commands`. It returns the same JSON shapes (`components → main → capability → attribute → {value, timestamp}`), adds 80–220 ms of network latency, and returns 404 and 422 errors the way the real API does.
- The app talks to it through the **same** `SmartThingsRobotGateway` it uses for the real cloud. Only the HTTP transport is swapped.
- The simulated robot behaves physically: the battery drains while cleaning and charges on the dock, parts wear, telemetry has noise, a fault develops during cleaning and raises its error code, and commands take time (a 3 s self-test, a 6 s firmware update). The robot refuses to clean while jammed and refuses to clear an error whose cause is still there.
- Physical actions the owner performs, such as cutting hair off the brush, go to the virtual robot through `PhysicalWorld`. With the real robot this is a no-op, because the owner's hands do the work.
- In AR, a 3D model of the robot is placed on the real floor where you tap. With a real robot, you tap the physical robot instead and labels are projected onto it.
- The sound check uses synthesised robot audio in virtual mode and the microphone in real mode.

The demo starts with the robot stopped on **Error C12, main brush jammed**, as in the concept. Other scenarios are available through `VirtualFault`: wheel hair, LiDAR blocked, filter clogged and dirty cliff sensors.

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

## Running it

Requirements: JDK 17+, Android SDK 36. Use an ARCore-capable phone or tablet for AR. Without ARCore, the app falls back to a live 2D robot view.

```bash
# 1. Session relay (needed for the expert and tablet features)
./gradlew :relay:run                      # listens on :8080, or set PORT

# 2. App
./gradlew :app:installDebug               # set sra.relayUrl=ws://<your-pc-ip>:8080 for a real device
```

**Demo flow**
1. Phone: **Diagnose in AR** → tap the floor → the robot appears with the main brush flagged red.
2. **Start guided fix** → follow the steps. The 3D robot turns over, the brush is highlighted with each cue, and **Run test** spins the brush on the robot until it passes.
3. To show the expert path: phone → **Talk to a Samsung expert**. A 6-digit code appears on the AR screen.
4. Tablet: **Join as Samsung expert** with that code. Tap the robot to place a mark, and it appears in the phone's AR view. Then try **Run self-test** or **Push firmware update**.
5. A second tablet, or the same one, can join as **guide screen** to show the current step in large text next to the phone.

## Tests

```bash
./gradlew test            # core, relay and app JVM tests
./gradlew :app:assembleDebug :app:lintDebug
```

- **core (23 tests):** the virtual robot's REST shapes and behaviour, diagnosis for every fault, the sound classifier, a full guided fix on the virtual robot, the escalate-to-expert path, AR projection and flip maths, stuck-spot clustering, and the session protocol round trip.
- **relay (3 tests):** rooms, broadcast, the relay overriding a spoofed sender, state sync for late joiners, and rejecting connections that don't join first.
- **app (3 tests):** the real-mode OkHttp transport against a mock SmartThings server (bearer token, paths, command body); phone, expert and tablet clients through a live relay; and the AR flip display logic.

What isn't covered by automated tests: the ARCore camera, rendering and touch flow. That code compiles and passes lint, but it has to be tried on an ARCore device.

## Next steps

- Live video from the owner's camera to the expert (WebRTC). The session currently shares robot data, marks and steps, but not video.
- Automatic robot recognition (ARCore Augmented Images or an ML model) in place of tapping.
- Map the real Jet Bot capabilities once it is onboarded, and tune the sound-check thresholds on real recordings.
- Authentication for relay rooms and a parts-ordering integration.
