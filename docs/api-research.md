# VR Box Player — API / version research

Checked 2026-12-29 against Maven metadata (Mozilla Maven, Google Maven
`dl.google.com/dl/android/maven2`, Maven Central) and official docs.
Nothing here was tested on a device — this is desk research only.

## 0. The big compatibility decision (read first)

The brief pins **minSdk 26, compileSdk 34, JDK 17**. The *current* (Dec 2026)
library releases no longer target that stack: e.g. GeckoView 162's POM
requires `kotlin-stdlib 2.4.21` and `androidx.core 1.19.1`, and current
AndroidX releases are built against newer compileSdk/AGP. Two coherent options:

| | A. Pinned 2024 stack (compileSdk 34) | B. Modern stack (recommended if compileSdk may rise) |
|---|---|---|
| AGP / Gradle / Kotlin | 8.5.2 / 8.7 / 2.1.20 | current AGP 9.x / Gradle 9.x / Kotlin 2.4.21 |
| compileSdk | 34 | 35/36 (whatever AGP 9 requires) |
| GeckoView | 131.0.20241011205646 (old engine — security debt) | 162.0.20261218144139 |
| Media3 | 1.4.1 | 1.11.2 |
| CameraX | 1.3.4 | 1.7.0 |
| MediaPipe tasks-vision | 0.10.14 | 1.5.0 |

Option A builds on JDK 17/compileSdk 34 but ships a 2-year-old browser engine.
Option B is what a real release should use. **Decision needed from Labib**;
the code APIs below are the same in both, except where noted.

Version facts verified from `maven-metadata.xml` (2026-12-29):
GeckoView latest `162.0.20261218144139`; MediaPipe tasks-vision `1.5.0`;
Media3 latest stable `1.11.2` (1.12.0-rc02 is a pre-release); CameraX latest
stable `1.7.0` (1.8.0-alpha01 pre-release); AGP latest stable `9.5.3`;
Kotlin latest stable `2.5.0` (2.5.20-Beta1 pre-release).

---

## 1. GeckoView

### Coordinate / repository

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        google(); mavenCentral()
        maven { url = uri("https://maven.mozilla.org/maven2/") }
    }
}
// app/build.gradle.kts
implementation("org.mozilla.geckoview:geckoview:162.0.20261218144139") // option B
// implementation("org.mozilla.geckoview:geckoview:131.0.20241011205646") // option A
```

Note: the AAR is huge (~251 MB for v162 per its Gradle module metadata,
all ABIs + engine). Use ABI splits / `ndk.abiFilters` (arm64-v8a at minimum)
or the APK will be enormous. Per-ABI GeckoView artifacts also exist on
Mozilla Maven (e.g. `geckoview-arm64-v8a`) — verify exact artifact names in
the repo listing before using; not verified here.

### Rendering into an OpenGL texture (no GeckoView widget) ✅ possible

There is **no `GeckoSession.setSurface()`**. The real API is
`session.acquireDisplay()` → `GeckoDisplay`, then
`display.surfaceChanged(SurfaceInfo)`. Mozilla's own test code does exactly
the VR pattern: `SurfaceTexture` → `Surface` → `surfaceChanged(...)`.
(Sources: GeckoSessionTestRule / TestRunnerActivity in mozilla-central,
found via search; GeckoView.java itself uses
`mDisplay.acquire(session.acquireDisplay())` + `SurfaceInfo.Builder`.)

```kotlin
// On GL thread: create external-OES texture, then:
val surfaceTexture = SurfaceTexture(oesTexId).apply {
    setDefaultBufferSize(1920, 1080) // browser viewport px
}
val surface = Surface(surfaceTexture)
val display: GeckoDisplay = session.acquireDisplay()
display.surfaceChanged(
    GeckoDisplay.SurfaceInfo.Builder(surface)
        .size(1920, 1080)
        .build()
)
// Each frame: surfaceTexture.updateTexImage(); sample OES texture on VR quad.
// Teardown (order matters):
display.surfaceDestroyed()
session.releaseDisplay(display)
surface.release(); surfaceTexture.release()
```

Caveats / uncertainties:
- `SurfaceInfo.Builder` also has `.surfaceControl(...)` and
  `.newSurfaceProvider(...)` used by the GeckoView widget for surface
  recovery; a bare Surface (as in Mozilla tests) works, but if Gecko's
  compositor loses the surface it may ask for a new one via
  `NewSurfaceProvider` — implement it to re-supply a fresh Surface, or
  recreate the display. **Untested — must verify on device.**
- Only one display per session at a time; tab switching = release display
  from old session, acquire on new session (or keep one session per tab and
  move the display). Background sessions without a display are paused.
- Set `session.setActive(true/false)` and `session.setFocused(...)` when
  switching tabs, mirroring what GeckoView does.
- Screen origin / dynamic toolbar APIs (`display.screenOriginChanged`,
  `setDynamicToolbarMaxHeight`) are widget concerns; ignore in VR.

### Input forwarding

Touch: `session.panZoomController.onTouchEvent(motionEvent)` — pointer
coordinates must be **relative to the display surface** (i.e. browser
viewport pixels). This is exactly what `GeckoView.onTouchEvent` forwards to.
Also available: `onMouseEvent(...)` (desktop-like hover/click — arguably
better for a hand cursor), `onMotionEvent(...)`, `onDragEvent(...)`,
`setScrollFactor(Float)`, `setIsLongpressEnabled(Boolean)`.

```kotlin
fun sendTouch(action: Int, xPx: Float, yPx: Float, downTime: Long) {
    val now = SystemClock.uptimeMillis()
    val ev = MotionEvent.obtain(downTime, now, action, xPx, yPx, 0)
    session.panZoomController.onTouchEvent(ev) // UI thread
    ev.recycle()
}
// Pinch = ACTION_DOWN + ACTION_UP at cursor; pinch-drag = DOWN/MOVE…/UP
// (Gecko does its own scrolling/fling from the MOVE stream).
```

Text input / in-VR keyboard: `session.textInput` (`SessionTextInput`):
- `setView(view)` — needed for full IME functionality; without a View it runs
  in reduced "viewless" mode.
- `onKeyDown/onKeyUp(keyCode, keyEvent)` — forward synthesized KeyEvents
  (works for English letters, digits, DEL, ENTER).
- `onCreateInputConnection(editorInfo)` returns an `InputConnection` —
  `commitText("বাংলা", 1)` should insert Bangla text, but **composing-text
  behaviour in viewless mode is unverified; test on device.**
- Set a `GeckoSession.TextInputDelegate` (via `session.textInput.delegate`)
  to be told when a text field gains/loses focus (`onShowSoftInput` /
  `onHideSoftInput` style callbacks) so the VR keyboard opens automatically.
  Exact callback names: verify in IDE against the pinned version.
- Voice input: run Android `SpeechRecognizer` in the app, `commitText` the
  result. (Recognizer needs network on most devices; bn-BD support varies.)

### Delegates the embedder must implement

On each `GeckoSession`: `setNavigationDelegate` (URL/title/canGoBack,
`onNewSession` for popups/target=_blank), `setProgressDelegate`
(load start/stop, progress), `setContentDelegate` (title, fullscreen
requests — important for YouTube fullscreen!), `setPromptDelegate`
(alert/confirm/prompt/file-picker/date-time — without it JS dialogs and
`<input type=file>` silently fail), `setPermissionDelegate` (camera/mic/
location/geolocation prompts), `setHistoryDelegate` (visit recording for
history/bookmarks), `setMediaDelegate` / `setMediaSessionDelegate`
(media playback state), `setSelectionActionDelegate` (text selection),
`setScrollDelegate`, `setAutofillDelegate`. Runtime-level:
`GeckoRuntime.create(context)`, settings via `GeckoRuntimeSettings.Builder`
(user agent, etc.), one runtime per process.

Fullscreen: web fullscreen arrives via `ContentDelegate.onFullScreen(session,
fullScreen)` — in VR, respond by enlarging the quad / resizing the
SurfaceTexture buffer, not by rotating the activity.

### WebExtensions

`runtime.webExtensionController` (`WebExtensionController`):

```kotlin
val ctrl = runtime.webExtensionController
ctrl.list()                                   // GeckoResult<List<WebExtension>>
ctrl.install("https://addons.mozilla.org/.../x.xpi")  // must be Mozilla-signed
ctrl.installBuiltIn("resource://android/assets/extensions/…/") // bundled in APK
ctrl.enable(ext, WebExtensionController.EnableSource.USER)
ctrl.disable(ext, WebExtensionController.EnableSource.USER)
ctrl.uninstall(ext)
ctrl.update(ext)
ctrl.setPromptDelegate(promptDelegate) // install/update permission prompts
// + AddonManagerDelegate: onInstalled/onEnabled/onDisabled/onUninstalled/onReady…
```

Facts: installed extensions persist across runtime restarts; `install()`
requires Mozilla-signed XPIs (AMO). Only extensions compatible with
Firefox for Android / GeckoView APIs work — many desktop extensions use
APIs or UI surfaces (sidebar, devtools) that don't exist here, and
extension popups/options pages need embedder UI (open
`ext.metaData.optionsPageUrl` / popup URL in a session). Setter name for the
AddonManagerDelegate: verify in IDE (not confirmed from docs fetched here).
Source: https://source.firefox.dev/docs/mobile/android/geckoview/design/managing-extensions.html
and the WebExtensionController javadoc on mozilla.github.io/geckoview.

### Google / YouTube sign-in — honest status ⚠️

- Google's OAuth policy blocks sign-in in **embedded user-agents**
  (`Error 403: disallowed_useragent`), enforced since 2021-09-30; the policy
  targets WebView-class components the developer controls.
  (Secondary sources found; Google's own policy page was not fetched —
  treat wording as paraphrase.)
- GeckoView is a full browser engine (Firefox for Android signs into
  Google/YouTube fine), so YouTube *website* login in GeckoView **may**
  work — but an unknown embedder app with a non-Firefox user agent can also
  hit "This browser or app may not be secure" blocks. **Not verified;
  cannot be verified without a device test.** Do not promise sign-in works.
  Do not spoof a Chrome/Firefox UA to evade Google's checks (policy risk).
- YouTube browsing/playback without sign-in works in GeckoView generally;
  age-restricted / sign-in-required videos will not play. No downloading,
  per brief and YouTube ToS.

---

## 2. MediaPipe Hand Landmarker

```kotlin
implementation("com.google.mediapipe:tasks-vision:0.10.14") // option A (AAR exists, verified)
// implementation("com.google.mediapipe:tasks-vision:1.5.0") // option B, latest stable
```

Model (float16, ~7.8 MB, HEAD-verified 200):
`https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task`
→ bundle as `assets/hand_landmarker.task`.

```kotlin
val base = BaseOptions.builder()
    .setModelAssetPath("hand_landmarker.task")
    .setDelegate(Delegate.GPU)          // fall back to CPU if create fails
    .build()
val options = HandLandmarker.HandLandmarkerOptions.builder()
    .setBaseOptions(base)
    .setRunningMode(RunningMode.LIVE_STREAM)
    .setNumHands(2)
    .setMinHandDetectionConfidence(0.5f)
    .setMinHandPresenceConfidence(0.5f)
    .setMinTrackingConfidence(0.5f)
    .setResultListener { result, _ -> /* background thread! */ }
    .setErrorListener { e -> Log.e(TAG, "hand", e) }
    .build()
val landmarker = HandLandmarker.createFromOptions(context, options)

// Per camera frame (background executor):
imageProxy.use { proxy ->
    val mpImage = BitmapImageBuilder(proxy.toBitmap()).build()
    val ipo = ImageProcessingOptions.builder()
        .setRotationDegrees(proxy.imageInfo.rotationDegrees).build()
    landmarker.detectAsync(mpImage, ipo, SystemClock.uptimeMillis())
}
```

- Result: `result.landmarks(): List<List<NormalizedLandmark>>` — per hand,
  21 landmarks, normalized x/y (0–1, origin top-left of the *rotated* image),
  z = depth relative to wrist. Index fingertip = index **8**, thumb tip = **4**,
  wrist = 0, middle MCP = 9. Also `result.handedness()` (Left/Right +
  score), `result.worldLandmarks()`, `result.timestampMs()`.
- `MediaImageBuilder(android.media.Image)` requires RGBA_8888 frames
  (CameraX `OUTPUT_IMAGE_FORMAT_RGBA_8888`); `BitmapImageBuilder` +
  `ImageProxy.toBitmap()` is the documented CameraX path and avoids
  lifetime pitfalls with the underlying Image. Bitmap conversion costs CPU;
  at 640×480 / 15–30 fps it's acceptable. **Close the ImageProxy promptly**
  or CameraX stalls (with KEEP_ONLY_LATEST it drops instead).
- LIVE_STREAM `detectAsync` drops frames internally when busy; timestamps
  must be monotonically increasing (use `SystemClock.uptimeMillis()`).
- Result listener runs on a MediaPipe background thread — post to GL/UI
  via a volatile state holder; never touch GL from it.
- Rear camera + landscape: mind `rotationDegrees` and mirroring — the user
  faces the rear camera through the box opening, so landmark x may need
  mirroring for natural cursor motion. Calibration screen should absorb this.
- Source: https://developers.google.com/edge/mediapipe/solutions/vision/hand_landmarker
  and .../solutions/prepare_data

## 3. Media3 ExoPlayer

```kotlin
implementation("androidx.media3:media3-exoplayer:1.4.1") // A; 1.11.2 = B
implementation("androidx.media3:media3-ui:1.4.1")        // only if PlayerView/SubtitleView used in 2D setup
implementation("androidx.media3:media3-session:1.4.1")   // only for MediaSession/notification; optional in VR
// media3-exoplayer-hls / -dash only if streaming formats are needed (not local files)
```

```kotlin
val player = ExoPlayer.Builder(context).build()
player.setVideoSurface(Surface(surfaceTexture)) // OES texture on VR quad
// MUST clear before surface dies: player.setVideoSurface(null) / clearVideoSurface()
player.setMediaItems(items, startIndex, startPositionMs) // resume position
player.prepare(); player.playWhenReady = true
player.seekTo(ms); player.seekToNextMediaItem(); player.seekToPreviousMediaItem()
player.setPlaybackSpeed(1.25f)
player.volume = 0.8f            // 0f..1f, player-local (not device volume)
```

Subtitles:
```kotlin
// Preferred language (embedded + side-loaded):
player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
    .setPreferredTextLanguage("bn")
    .setSelectTextByDefault(true)
    .build()
// Explicit track pick from player.currentTracks:
val group = /* Tracks.Group with type == C.TRACK_TYPE_TEXT */
player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
    .build()
// Off: .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
// Side-loaded .srt: MediaItem.Builder().setSubtitleConfigurations(listOf(
    MediaItem.SubtitleConfiguration.Builder(uri)
        .setMimeType(MimeTypes.APPLICATION_SUBRIP).setLanguage("bn").build()))
```
Cue rendering in VR: add a `Player.Listener.onCues(CueGroup)` and draw cues
in GL (SubtitleView is a 2D View — unusable on the VR quad). Note the
`onCues` signature changed across Media3 versions (`List<Cue>` →
`CueGroup`); verify against pinned version. Same for
`setOverrideForType` vs older `addOverride` — both seen in docs; verify.
360/180/SBS are **rendering** modes (sphere/hemisphere/quad UV mapping in
our shader), not ExoPlayer features. Source:
https://developer.android.com/reference/kotlin/androidx/media3/common/Player

## 4. Google Cardboard SDK — verdict: custom shader route

- **No maintained Maven artifact.** `com.google.cardboard:sdk` returns 404
  on both Google Maven and Maven Central (checked 2026-12-29). The SDK is
  source-only: github.com/googlevr/cardboard (latest release v1.36.0,
  2026-10-15 per GitHub API; not archived).
- What it provides: a **C API** (`sdk/include/cardboard.h`) — head tracker
  (gyro+accel Kalman), lens distortion (projection matrices, distortion
  mesh, QR viewer-params scanning), distortion renderer (GLES2/3, Vulkan).
  Android use = NDK build + JNI you write yourself (HelloCardboard sample);
  there is a `java_api` in-tree but no published AAR, so we'd vendor/build
  native code with the NDK — heavy for a Kotlin/OpenGL app and a CI burden.
- **Pragmatic route (recommended):** render scene to FBO, then a barrel-
  distortion fragment shader per eye + `TYPE_ROTATION_VECTOR` head tracking
  (sensor fusion done by Android; remap axes for landscape, low-pass /
  predict slightly). This is what most Cardboard-style Kotlin apps do.
  Trade-off: no QR-code viewer calibration, no Cardboard button; expose
  distortion/eye-distance sliders in Settings instead (brief already asks).
- Default distortion coefficients commonly used for Cardboard V1 viewer
  params: k1 ≈ 0.441, k2 ≈ 0.156, inter-lens distance ≈ 60 mm,
  screen-to-lens ≈ 42 mm. **Flagged approximate** — from memory of the
  Cardboard device-params proto defaults, not re-verified against source
  in this pass; tune on a real viewer and make them user-adjustable.
  Shader form: `r' = r * (1 + k1*r² + k2*r⁴)` applied as inverse mapping
  when sampling the eye FBO (sign/convention must be checked visually).
- Sources: https://developers.google.com/cardboard/develop/c/quickstart ,
  https://developers.google.com/cardboard/reference/c/group/lens-distortion

## 5. CameraX

```kotlin
val camerax = "1.3.4" // A; 1.7.0 = B
implementation("androidx.camera:camera-core:$camerax")
implementation("androidx.camera:camera-camera2:$camerax")
implementation("androidx.camera:camera-lifecycle:$camerax")
```

```kotlin
val analysis = ImageAnalysis.Builder()
    .setTargetResolution(Size(640, 480)) // or ResolutionSelector in newer versions
    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST) // ML: drop stale frames
    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888) // + toBitmap()
    // or OUTPUT_IMAGE_FORMAT_RGBA_8888 if using MediaImageBuilder
    .build()
analysis.setAnalyzer(backgroundExecutor) { proxy -> /* detectAsync; proxy.close() */ }
cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
```

`STRATEGY_KEEP_ONLY_LATEST` is the correct backpressure for hand tracking
(never queue old frames). `setTargetResolution` is deprecated in newer
CameraX in favour of `ResolutionSelector` — verify per pinned version.
Thermal: drop analysis resolution / skip frames when hot; CameraX itself
has no thermal API — use `PowerManager.getCurrentThermalStatus()` (API 29+,
guard for minSdk 26) or `addThermalStatusListener`.

## 6. Kotlin / AGP / Gradle for JDK 17 + compileSdk 34

Verified compatibility (Kotlin docs table + AGP requirements):
AGP 8.5 needs Gradle ≥ 8.7, JDK 17, max API 34. Kotlin 2.1.20 supports
Gradle 7.6.3–8.12.1 and AGP 7.3.1–8.7.2.

```properties
# gradle/wrapper/gradle-wrapper.properties
distributionUrl=https\://services.gradle.org/distributions/gradle-8.7-bin.zip
```
```kotlin
// root build.gradle.kts
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.20" apply false
}
// app: compileSdk = 34, minSdk = 26, targetSdk = 34
// compileOptions/kotlinOptions jvmTarget = 17
```

Sources: https://kotlinlang.org/docs/_llms/gradle-configure-project.txt
(compatibility table), AGP release notes via search summary.

## Open uncertainties (must test on device)

1. GeckoView bare-Surface display stability + NewSurfaceProvider recovery.
2. Viewless `SessionTextInput` Bangla `commitText` behaviour.
3. Google/YouTube sign-in in our embedder (may be blocked — report honestly).
4. Extension popup/options UI handling; AddonManagerDelegate setter name.
5. Cardboard default distortion coefficients (tune visually).
6. Media3 `onCues` / track-override API shape at the pinned version.
7. GeckoView per-ABI artifact names if used for APK size.
8. Option A vs B stack decision (compileSdk 34 pin vs modern libraries).
