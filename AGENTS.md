# Repository Guidelines

## Project structure

Synaptic is a multi-module Android application:

- \`:app\` — Android entry point and UI. Compose screens are under \`app/src/main/java/com/synaptic/ai/ui/\`, including chat, settings, diagnostics and logcat.
- \`:core\` — Shared preferences, Room persistence, data models, device telemetry history, device information and tool registry.
- \`:llm\` — GGUF model management, prompt construction, JNI bridge and native inference runtime.
- \`:tools\` — Agent tool execution, app-resource inspection, process monitoring and Shizuku integration.

Native sources are in \`llm/src/main/cpp/\`. Packaged Android shared libraries are in \`llm/src/main/jniLibs/arm64-v8a/\`. The packaged native runtime currently targets **arm64-v8a**.

## Build and test

Use JDK 17 and Android SDK API 35. Run commands from the repository root.

Windows:

- \`.\gradlew.bat :app:assembleDebug\` — build the debug APK.
- \`.\gradlew.bat :app:testDebugUnitTest\` — run local unit tests.
- \`.\gradlew.bat :app:installDebug\` — build and install on a connected device.
- \`.\gradlew.bat clean\` — remove generated Gradle build outputs.

The debug APK is written to \`app/build/outputs/apk/debug/app-debug.apk\`.

## Native runtime rules

- The JNI bridge and CMake configuration live in \`llm/src/main/cpp/\`.
- Runtime libraries live in \`llm/src/main/jniLibs/arm64-v8a/\` and are tracked through Git LFS. Ensure Git LFS has downloaded the real binaries before building.
- Do not delete, replace or rebuild native libraries without checking ABI, linked dependencies, Vulkan support and 16 KB page-size alignment.
- The repository does not currently include a portable native-library rebuild script. A rebuild requires the matching llama.cpp source, NDK, Vulkan SDK and host shader compiler.

## Coding conventions

- Use Kotlin with four-space indentation and idiomatic Android/Kotlin style.
- Use PascalCase for classes and primary source files; camelCase for functions, properties and variables.
- Keep UI code in the existing \`app/.../ui/\` package structure.
- Keep shared data and preferences in \`:core\`, inference/JNI code in \`:llm\`, and tool implementations in \`:tools\`.
- Preserve existing Gradle Groovy conventions. Avoid unrelated formatting changes in JNI and native code.

## Change validation

- Run the relevant unit tests and at least \`.\gradlew.bat :app:assembleDebug\` for build-affecting changes.
- For native runtime changes, additionally verify the resulting libraries' ABI, dependencies and 16 KB alignment, then test on an ARM64 Android device.
- Describe changes to native libraries, model loading, permissions and device-specific behavior in the commit message or pull request.
