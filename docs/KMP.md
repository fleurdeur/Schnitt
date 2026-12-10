# KMP scaffold + kfx feature plan

## KMP scaffold (no Android changes)

`kmp/` is a **separate Gradle build**. The root `settings.gradle.kts` is untouched,
so `:app` (Android) cannot be affected. It defines `:shared` with
`androidTarget`, `iosX64`, `iosArm64`, `iosSimulatorArm64`, Compose Multiplatform,
and a static `SchnittShared` framework for Xcode.

Verification needs a Mac for the iOS targets (Kubernetes/Native can't be compiled
on Windows). Run from a Mac:

```
cd kmp && ./gradlew :shared:compileKotlinIosArm64
cd kmp && ./gradlew :shared:assembleSchnittSharedFramework
```

Phases (each keeps the Android build green):
1. Theme/shell in `commonMain` (done in scaffold).
2. Move portable UI screens one at a time from `shared/kotlin/.../ui` into `commonMain`,
   leaving the Android copies in place until the KMP copy is verified.
3. Add `expect`/`actual` platform services (files, URI, WebView, share, media) in
   `androidMain`/`iosMain`.
4. Wire `SchnittShared.framework` into `ios/project.yml` and rebuild the unsigned IPA.
5. Port the native engine to Metal/arm64 iOS (GPU/engine explicitly out of scope).

## kfx features - one at a time

The kfx folder is decompiled bytecode. Searching for rig produced a single real
data class (`defpackage/gMUPWL.java`: `RigBoneShape(key, head, tail, halfWidth,
depth)`); the other hits were obfuscated-name collisions in WorkManager/ExoPlayer.
So the rig system is **not** recoverable in bulk from this folder.

Queue (each item = deobfuscate the feature cluster, reimplement cleanly in
Schnitt's own model/UI, add unit tests):
1. Rig 2D - bone chain: head/tail, half-width, depth, parent transforms.
2. Puppet physics - spring/damping on rig points.
3. Depth of field - focus plane + blur radius effect.
4. Text styles / text animator - per-character/word range weights.
5. Preview optimization - cache/shader reuse without export differences.
6. Expressions - bind one layer's property to another (Schnitt already has
   pick-whip; extend that rather than duplicate).

I will not paste obfuscated decompiled code into Schnitt: each feature gets a
clean implementation with tests, which is how AbsentMotion itself handles
compatibility.
