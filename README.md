# Synaptic

Synaptic is an Android application for running local GGUF language models on-device. The project combines an Android UI, shared app logic, a llama.cpp/ggml JNI inference layer, and agent tool integrations.

## Project layout

- \`:app\` — Android application entry point, Compose UI, model import, settings, chat, shell and logcat screens.
- \`:core\` — Shared preferences, data models, Room persistence, device snapshot and tool registry.
- \`:llm\` — GGUF model lifecycle, prompt construction, JNI bridge, native C++ code and packaged ARM64 runtime libraries.
- \`:tools\` — Agent tool execution, app-resource inspection, process monitoring and Shizuku integration.
- \`.github/workflows/\` — Android build/release workflow and optional Claude Code workflow.

## Native runtime

The packaged native libraries are stored in:

\`llm/src/main/jniLibs/arm64-v8a/\`

These files are tracked with Git LFS. Clone or download the repository with Git LFS enabled so the actual shared libraries are checked out instead of small LFS pointer text files. The current packaged native runtime targets **arm64-v8a**.

The JNI C++ bridge and CMake configuration are in \`llm/src/main/cpp/\`. The repository does not currently provide a portable native-library rebuild script. Rebuilding requires the matching llama.cpp source revision, Android NDK, Vulkan SDK and host shader compiler; do not assume machine-specific paths are portable.

## Build

Requirements:

- JDK 17
- Android SDK with API 35
- Android SDK CMake 3.22.1
- Android NDK compatible with the configured Android Gradle Plugin
- Git LFS for the packaged native libraries

On Windows:

\`\`\`powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
\`\`\`

The debug APK is generated at:

\`app/build/outputs/apk/debug/app-debug.apk\`

## Important maintenance notes

- Do not remove or replace the ARM64 \`.so\` files without verifying their ABI, dependencies, Vulkan support and 16 KB page-size alignment.
- Do not commit local Gradle caches, build outputs, device logs, backups, GGUF model files or machine-specific diagnostics.
- Keep native runtime changes and build configuration changes in focused commits, and run a build before publishing them.
