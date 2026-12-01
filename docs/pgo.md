# Profile-guided optimization of WebKit

The arm64 WebKit packages are built with profile-guided optimization (PGO) and ThinLTO once cerbero's wpewebkit recipe
pins a profile for their WebKit, and without them until then: the compiler lays out and inlines code by how often it ran
while a device ran benchmarks. On a Pixel 7 this made Speedometer 3.1 29% faster (22.5% with Speedometer left out of the
training), MotionMark 31% and JetStream 2 4.6%, with as much code as a build without it. The x86_64 packages, used on
emulators, are built without it.

A profile belongs to one WebKit version and one architecture, so each WebKit bump is trained again:

| What | Where |
|---|---|
| Instrumented packages, which write a profile while they run: `wpewebkit-pgogen-android-arm64-<version>.tar.xz` and `-runtime.tar.xz` | `https://wpewebkit.org/android/bootstrap/<version>/`, built by the cerbero CI with `WPEWEBKIT_PGO_ARM64=generate` in runs started by hand with `pgo_generate` |
| The trained profile, `wpewebkit-android-arm64-<version>.profdata.xz`, and a `.json` that says how it was made | Next to the packages |
| The profile a WebKit build uses | `pgo_profiles` in cerbero's `recipes/wpewebkit.recipe`: its URL and sha256 |

## Making an instrumented app

```
./tools/scripts/bootstrap.py -a arm64 --pgo-generate                  # the published instrumented packages
./tools/scripts/bootstrap.py -a arm64 --pgo-generate --packages <dir>  # those of a cerbero CI run (gh run download)
./tools/scripts/bootstrap.py -a arm64 --pgo-generate --build           # built with Cerbero
./gradlew :tools:minibrowser:assembleDebug
```

Training needs a debuggable app, as it reads the profiles with `run-as`. The instrumented WebKit is 2-3 times
slower. It only writes profiles when the app's data directory has `files/pgo`, which `tools/pgo/train` creates.

## Training a profile

Use an arm64 device with the screen unlocked; it needs no network.

```
./tools/pgo/fetch-benchmarks
./tools/pgo/train --apk tools/minibrowser/build/outputs/apk/debug/minibrowser-arm64-v8a-debug.apk
./tools/pgo/merge build/pgo/training/<date> --version <version of the instrumented packages>
```

`fetch-benchmarks` downloads Speedometer 3.1, JetStream 2.2 and MotionMark 1.3.1 at pinned revisions into
`build/pgo/www` and adds to each a script (`tools/pgo/hooks`) that starts it and posts its score. `train` serves them
to the device over `adb reverse` and runs each in a fresh session of the app, then copies the raw profiles that the
app's UI, web and network processes wrote into `build/pgo/training/<date>/<workload>/`. It keeps the device awake and
in portrait while it runs, and restores its settings at the end. A run takes about 10 minutes on a Pixel 7. A
benchmark that does not finish in time (10 minutes for JetStream, 15 for MotionMark, 25 for Speedometer) is stopped,
and the profile of what ran is kept.

`merge` merges the raw profiles with the `llvm-profdata` of the project's NDK (the NDK that builds WebKit: a profile
written by a newer `llvm-profdata` cannot be read), checks that the UI, web and network processes and Skia all have
counts, and writes the profile, `build/pgo/wpewebkit-android-arm64-<version>.profdata`, which
`bootstrap.py --build --pgo-profile` takes to try it before publishing it, a compressed copy to publish, `.profdata.xz`,
and its `.json`.

Profiles come from a phone, not an emulator: a profile only matches the architecture and the code it was trained on,
emulators on x86 hosts run x86_64, and they render with a software GPU (SwiftShader), which takes other paths through
Skia and ANGLE than a phone's GPU.

## In a WebKit bump

1. Start cerbero's CI by hand on the branch of the bump, which must be in the cerbero repository, with `pgo_generate`:
   `gh workflow run build.yml --ref <branch> -f pgo_generate=true`. The run keeps the instrumented arm64 packages as
   the `wpe-deps-arm64-pgogen` artifact. Pull request runs do not build them.
2. Make an instrumented app from them (`--packages`), train and merge as above.
3. Publish the `.profdata.xz` and the `.json` with cerbero's `.github/scripts/upload.py`, which prints the name it
   gives the file on the server.
4. Add a commit to the pull request that pins that file and the sha256 `merge` printed in `pgo_profiles`. Its CI run
   builds the arm64 packages with the profile.

Until a version has its own profile, the recipe keeps the previous one: profiles of older WebKit versions still
apply to the code that did not change.

## Building with a profile

`bootstrap.py --build` builds with the profile the recipe pins. `--pgo-profile <file>` builds with another merged
`.profdata`, `--pgo-profile none` without a profile. Debug builds never use the pinned profile. The recipe reads the
same choices from the environment, `WPEWEBKIT_PGO_ARM64=generate|none|<path>`, and `WPEWEBKIT_LTO=thin|full|off`
overrides the ThinLTO that comes with a profile.

The recipe stops the build if the compiler cannot read the profile: WebKit would otherwise build without it.
