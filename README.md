# SpatialRemoteAssist

Proof of concept for **SmartThings AR Care**: remote diagnosis of a SmartThings robot vacuum in augmented reality, on Android phones and tablets.

The owner points a phone at the robot. The app reads the robot's live data from SmartThings, works out the likely fault, highlights the part on the robot in AR, and walks the owner through the fix step by step. The robot itself confirms the fix with a self-test. If that fails, a Samsung expert joins a live session from a tablet. The expert sees the same robot data, places marks that show up on the owner's AR view, and can run checks on the robot remotely.

## Two apps

The build makes two APKs from one code base:

| App | For | Does |
| --- | --- | --- |
| **AR Care** (`app-owner-debug.apk`) | The robot owner's phone (and optionally a tablet) | Connects to the robot, AR diagnosis, guided fix, stuck-spot replay, sound check. Starts a help session and streams its AR view to the expert. A tablet can join as a large **guide screen**. |
| **AR Care Expert** (`app-expert-debug.apk`) | The Samsung expert's tablet | Joins with the 6-digit code. Sees the owner's live AR video with the same labels, the robot's live data and the AI likely causes. Taps the robot in the video to mark a spot, which appears in the owner's AR. Runs self-tests, firmware updates and more on the owner's robot. |

Both can be installed side by side on one device.

## What's in the POC

| Feature | Where |
| --- | --- |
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

Install **AR Care** on an ARCore phone and **AR Care Expert** on a tablet. Put both on the same Wi-Fi. If the venue's Wi-Fi blocks devices from seeing each other, turn on the phone's hotspot and connect the tablet to it.

1. **Phone (AR Care):** tap **Diagnose in AR**, move the phone over the floor, then tap the floor. The POWERbot appears with the main brush flagged red ("underneath").
2. **Start guided fix:** the model turns over, the brush is highlighted at each step, and **Run test** spins the brush on the robot until it passes.
3. **Live help:** tap **Talk to a Samsung expert**. The AR screen shows a code and the phone's address, e.g. `Code 482913 · 192.168.1.23`.
4. **Tablet (AR Care Expert):** enter the code and tap **Join session**. Within a few seconds the tablet shows the phone's live AR view with the same labels, plus the robot data and AI causes.
5. **Expert actions:** pick **Hair here** and tap the robot in the video; the mark appears on the phone in AR. Try **Run self-test** or **Push firmware update**; the phone runs them on the robot.
6. **Voice:** mics start muted, because two devices on speaker in the same room would howl. Tap **Mic off · tap to talk** on one device when needed.
7. **Optional:** a second tablet with AR Care can join as **Use this tablet as the guide screen** to show the current step in large text.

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

- **core (24 tests):** the virtual robot's REST shapes and behaviour, diagnosis for every fault, the sound classifier, a full guided fix on the virtual robot, the escalate-to-expert path, AR projection and flip maths, turning a tap on the video into a spot on the robot, stuck-spot clustering, and the session protocol.
- **relay (3 tests):** rooms, broadcast, the relay overriding a spoofed sender, state sync for late joiners, and rejecting connections that don't join first.
- **app (6 tests, run for both apps):** the real-mode SmartThings transport against a mock server; phone, tablet and expert linked through the session hosted inside the owner app; unknown codes refused; video-call signals delivered only to the addressed device; the cloud relay path; the AR flip display; and the POWERbot model's dimensions.

What isn't covered by automated tests: the ARCore camera and rendering, the WebRTC video and voice, and finding sessions on Wi-Fi. That code compiles and passes lint, but it needs a run on real devices.

## Next steps

- First run on real devices: check tracking, video quality and latency, and finding sessions on the venue Wi-Fi.
- Replace the procedural POWERbot model with Samsung's own 3D model when available (the renderer already takes coloured meshes per part).
- Onboard the POWERbot to SmartThings and map its real capabilities; tune the sound check on real recordings.
- For a truly remote expert: host the relay and add a TURN server.
