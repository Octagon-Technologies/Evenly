# `code/iosApp/` — the Xcode host and Kotlin/Native

Governs the iOS host app and anything that only breaks on Kotlin/Native. The shared framework is built from
`:shared` with `baseName = "Shared"`. Android host lives in `code/androidApp/`.

## Run it

```bash
code/iosApp/run-ios-sim.sh
```

Mirrors the Android Studio "iOS App (Simulator)" run config: boots or reuses a simulator, builds via
`xcodebuild` (which also compiles the shared Kotlin/Native framework), then installs and launches. **This is
the default surface for manual verification** — the owner usually has the simulator open, and running a
simulator and an Android emulator at once burns CPU/RAM for nothing. Defaults to the Debug configuration;
`CONFIG=Release ./run-ios-sim.sh` runs Release instead. Both point at the same cloud Supabase project —
`SupabaseConfig.USE_LOCAL` is a manual flag for local destructive QA, not tied to Debug/Release.

**Parallel sessions: a pool of simulators, two builds at a time.** Each checkout (main tree or worktree)
leases one simulator from a pool named `Evenly-sim-1` … `Evenly-sim-6` (`EVENLY_SIM_POOL_MAX`). It keeps that
one across runs. A slot passes to another checkout only once it is shut down or its checkout folder is gone. A
booted simulator counts as in use, since sessions leave the app running for the owner. The pool exists because the
Claude app asks for access per simulator: once you choose Always allow on each pool simulator, it stops asking.
Leases are in `~/Library/Caches/app.splitevenly/sim-pool/`. Old `Evenly-<folder>` simulators are deleted
once shut down. Never point a session at another checkout's simulator: two sessions on one simulator install
over each other's app and fake `SurfaceMetalRedrawer` crashes. Machine-wide, at most `EVENLY_BUILD_SLOTS` (default 2)
runs of this script build at once; the rest print who holds the slots and wait. More than two Kotlin/Native
builds on this 16 GB Mac swap and are slower overall. Debug builds use the 3g heap in `gradle.properties`,
like terminal builds, so one checkout needs one daemon. Xcode Release builds ask for 6g in the "Compile
Kotlin Framework" phase. When you are done, `./run-ios-sim.sh shutdown` frees that simulator's memory. Each
checkout's console log is `$TMPDIR/evenly-console-<folder>.log`.

**It launches signed in. Never drive the sign-in screen to get a session.** A Debug launch passes
`-debugEmail claude@sharecost.test -debugPassword test1234`, and on a signed-out launch the app signs in with
them before the first screen (`platform/DebugLaunchLogin.kt`, read in `App.kt`; ignored in release builds).
A session already on the simulator wins, whatever account it is. `DEBUG_EMAIL=<x>@sharecost.test` picks another
seeded test account (password `test1234`); `SIGNED_OUT=1` skips it when the change *is* the sign-in flow. If the
sim was relaunched some other way (the simulator tool's `launch`, a reinstall) and shows sign-in, relaunch
with the arguments instead of tapping:

```bash
xcrun simctl launch --terminate-running-process <udid> app.splitevenly -debugEmail claude@sharecost.test -debugPassword test1234
```

Android debug builds take the same pair as intent extras:
`adb shell am start -n app.splitevenly/.MainActivity --es debugEmail claude@sharecost.test --es debugPassword test1234`.

Compile-only check, much faster than a full Xcode build:

```bash
cd code && ./gradlew :shared:compileKotlinIosSimulatorArm64
```

**Android-green is not iOS-green.** Several APIs resolve on Android/JVM and fail on Native — most famously
`RoomDatabase.clearAllTables()`. Never declare a change green without the Native compile above.

**Simulator-green is not shippable-green either.** The command above builds the *simulator debug*
framework. The App Store archive needs `linkReleaseFrameworkIosArm64` — device arm64, opt mode,
whole-program — which is a far heavier link and the only one that can fail on memory:

```bash
cd code && ./gradlew -Dorg.gradle.jvmargs=-Xmx6g :shared:linkReleaseFrameworkIosArm64   # ~15 min; what an archive actually runs
```

It OOMs at 4g (`Compilation failed: Java heap space`), so the flag is required and the task refuses to run
without it; every other build uses the 3g default. Release-only breakage is invisible to every other check
in this repo.

## Ship it

Release/TestFlight steps, signing, and the App Store Connect prerequisites live in
`../RELEASE_SIGNING.md` (Android upload key) and `IOS_RELEASE.md` (archive + upload).

**Xcode Cloud** archives every push to `main`. Its machines have no JDK, `local.properties` or
`GoogleService-Info.plist`, so `ci_scripts/ci_post_clone.sh` supplies all three. Keep its Corretto version matched to
`../gradle/gradle-daemon-jvm.properties`. `POSTHOG_API_KEY` comes from the workflow's environment variables
in App Store Connect; without it the build still succeeds but has no analytics.
`GOOGLE_SERVICE_INFO_PLIST_BASE64` (a secret there) holds the plist; without it the script stops the build. Copy
its value with `base64 -i code/iosApp/iosApp/GoogleService-Info.plist | pbcopy`, and again if the plist changes.

## Kotlin/Native gotchas, all of them learned the hard way

- **A type-safe nav `Route` arg that is an enum crashes the NavHost on Native.** Use `String`; the tab arg
  does. This is the most repeated iOS-only crash in the repo.
- **`kotlinx-datetime`'s `Clock` moved to `kotlin.time.Clock`.** Import from there.
- **Use `KoinPlatform`, not `GlobalContext`, from iOS host code** — Native has no `GlobalContext`.
- **Coil 3 needs the Ktor network fetcher registered explicitly** (done in `App.kt`). There is no
  `ServiceLoader` on Native, so nothing auto-registers.
- **Empty AppIcon dark/tinted slots break the build.** Fill every slot in the asset catalog or remove the
  variants entirely. The catalog ships a single opaque 1024 `app-icon-1024.png` (no alpha, square: iOS
  applies its own mask) plus `LaunchBackground.colorset` for the launch screen.
- **The launch screen is `UILaunchScreen` in `Info.plist`, not a storyboard.** It paints
  `LaunchBackground` (brand blue) with no image: `SplashScreen.kt` draws the feather in on the same blue,
  so a launch image would blink out. The two blues must match or the hand-off flickers. iOS shows the
  launch colour's sRGB values as if they were Display P3 (more saturated), so `LaunchBackground` holds
  #3762E3's P3 coordinates (0.256, 0.380, 0.859) labelled sRGB, not the raw hex; verified on the sim
  as pixel-identical to Compose. Recompute it if the brand blue changes.
  iOS caches the launch screen per build number, through uninstalls and reboots: to see a change to
  it, build once with a different `CURRENT_PROJECT_VERSION` (`Configuration/Config.xcconfig`), then
  put it back. Root
  `AGENTS.md` §4.8 lists all three places that blue is declared.
- **The iOS 27.1 simulator cannot show "Allow Paste".** Reading a clip copied outside the app returns null with no
  prompt, so a copied sign-in code never fills in and "Paste code" says to copy it first. That is the simulator,
  not the app: set Settings → Apps → Evenly → Paste from Other Apps to Allow (the row appears after one try).
- **The simulator rejects Supabase TLS on some managed WiFi.** If sync fails only on the sim and only on a
  corporate/university network, suspect the network before the code.

## Host responsibilities the shared module cannot cover

- **Background upload completion.** `AppDelegate` must implement
  `handleEventsForBackgroundURLSession` for suspended-app completion of receipt uploads (session id
  `app.splitevenly.receiptUpload`). The shared side is `ReceiptUploadScheduler.ios.kt`; see
  `../shared/src/commonMain/kotlin/app/splitevenly/data/AGENTS.md` for the outbox design.
- **Push setup** is documented in `PUSH_SETUP.md` (same directory). Server triggers and the `aps-environment` entitlement are in place, and so are the APNs keys in Firebase (§3). A simulator receives real pushes. FCM reports `sent` even when iOS drops the message because notifications were never allowed, so check the permission first.
- **Never commit** `GoogleService-Info.plist` containing private data, or APNs `.p8`/`.p12` keys.

## Module shape

`:shared` uses the modern `com.android.kotlin.multiplatform.library` plugin, so it has **no
AndroidManifest** — the Android manifest and Firebase config live in `code/androidApp/`. Package is
`app.splitevenly` (not `com.evenly`).
