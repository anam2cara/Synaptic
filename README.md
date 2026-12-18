# Synaptic

Synaptic is an Android application for running local GGUF language models on-device. Its diagnostic tools collect Android telemetry and process data, perform deterministic analysis, and let the local model explain the measured results.

## Project layout

- \`:app\` — Android entry point, Compose UI, model import, chat, settings, diagnostics, and Logcat viewer.
- \`:core\` — Shared preferences, data models, Room persistence, device telemetry history, and tool registry.
- \`:llm\` — GGUF model lifecycle, prompt construction, JNI bridge, native C++ code, and packaged ARM64 runtime libraries.
- \`:tools\` — Device/process telemetry, resource analysis, Logcat collection, and Shizuku-backed named actions.
- \`.github/workflows/\` — Android build and unit-test workflow.

## Device diagnostics

The Diagnostics screen samples CPU, RAM, battery, storage, network, and Android thermal status every 60 seconds while the screen is open. Samples are stored locally in Room and retained for up to seven days.

Detailed CPU/SoC and GPU temperatures are best-effort readings from readable thermal zones through Shizuku. Android thermal severity is read through \`PowerManager\`. Some vendors do not expose per-component temperatures to the shell; unavailable sensors are reported as unavailable, never as zero.

Whole-device process snapshots and per-app resource snapshots require Shizuku. Process CPU is reported as one-core percentage and can exceed 100%. Device-wide RAM and GPU values are not attributed to an individual process.

The local model receives compact measured snapshots and deterministic classifications/trends. It should explain the evidence and limitations rather than inventing unavailable sensor data.

## Logcat access

The Logcat viewer supports:
- Synaptic process only.
- A selected installed app's visible process IDs.
- Android system/main/crash buffers through Shizuku.

The capture is bounded, sensitive-looking tokens are redacted, and clearing the viewer only clears the local screen; it does not clear the Android Logcat ring buffer. System-wide logs can contain private data and should be read only when needed.

## System actions

There is no unrestricted terminal feature in the product UI or agent tool registry. Privileged commands must use a named, validated action through Shizuku. The current system action is force-stopping one installed app; it requires explicit confirmation and cannot target Synaptic itself.

## Model settings

Each imported GGUF model has its own Vulkan backend and context settings. GPU layers can be set to automatic, CPU-only (0), or a manual count clamped to the model's layer count. Changes are applied when the model is next loaded. Manual offload may increase GPU memory use and cause driver instability on some devices.

## Native runtime

The packaged native libraries are stored in \`llm/src/main/jniLibs/arm64-v8a/\` and tracked with Git LFS. Clone or download the repository with Git LFS enabled so the actual shared libraries are checked out instead of LFS pointer text files. The native runtime currently targets **arm64-v8a**.

The JNI C++ bridge and CMake configuration are in \`llm/src/main/cpp/\`. The repository does not currently provide a portable native-library rebuild script. Rebuilding requires the matching llama.cpp source revision, Android NDK, Vulkan SDK, and host shader compiler.

## Build and test

Requirements:
- JDK 17.
- Android SDK API 35.
- Android SDK CMake 3.22.1.
- Android NDK compatible with the configured Android Gradle Plugin.
- Git LFS for packaged native libraries.

On Windows:

\`\`\`powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
\`\`\`

The debug APK is generated at \`app/build/outputs/apk/debug/app-debug.apk\`.

## Maintenance

- Do not remove or replace ARM64 \`.so\` files without verifying ABI, dependencies, Vulkan support, and 16 KB page-size alignment.
- Do not commit local Gradle caches, build outputs, device logs, backups, GGUF models, or machine-specific diagnostics.
- Run unit tests and build before publishing changes. Native/runtime changes also require on-device validation on an ARM64 Android device.
