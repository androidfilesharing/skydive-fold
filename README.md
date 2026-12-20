# Skydive Fold

A non-root Android OS agent for foldable and standard phones. It combines a local fast path, an optional real-time Live session, and a provider-agnostic cloud loop.

## What this fork changes

- On-device confirmation for send, post, pay, transfer, buy, and delete. Model `confirmed` / `sensitive` flags are ignored.
- Sensitive-field redaction on Accessibility screenshots, MediaProjection keyframes, and Live video frames.
- Independent Settings toggles for confirmation and redaction.
- API keys travel in headers, never in WebSocket query strings.
- Keystore encryption fails closed.
- Optional Shizuku support is off by default and limited to named, validated operations.
- First-class providers: OpenAI-compatible Chat/Vision/Tool Calling, Anthropic Messages, optional Gemini, and on-device GGUF (`llama.cpp`) for fully offline use.
- English UI, prompts, notifications, and default command language.
- Layouts and overlay placement work on foldables and standard single-screen phones.

## Setup

1. Install the debug or release APK.
2. Open **Settings** and choose a provider:
   - **OpenAI-compatible**: set base URL, model ID, and API key. Works with OpenAI, OpenRouter, Ollama/vLLM, or a self-hosted relay.
   - **Anthropic**: set the Messages API base URL, model ID, and API key.
   - **Gemini**: optional. Required only if you want Gemini Live voice.
   - **On-Device GGUF (Offline)**: use **GGUF Model Hunter** to rank and download a fitting model, or import a local `.gguf` file, then tap **Load**. After the model is on the device, typed commands run with no API key and no internet. Optional `mmproj` files can be stored, but UI-tree mode does not require vision.
3. On **Control**, enable Accessibility, Microphone, and Notifications.
4. Tap the floating Orb or say **Hey Sky**.

Press **Volume Down once** to stop any active task, gesture, or Live session.

## Build

Requirements: JDK 21, Android SDK API 36, Android NDK 28.2, and CMake 3.31.6. The first native build downloads the official llama.cpp v1.2.0 sources and compiles the `arm64-v8a` runtime.

```bash
./gradlew testDebugUnitTest assembleDebug
```

Optional release signing reads `SKYDRIVE_RELEASE_STORE_FILE`, `SKYDRIVE_RELEASE_STORE_PASSWORD`, `SKYDRIVE_RELEASE_KEY_ALIAS`, and `SKYDRIVE_RELEASE_KEY_PASSWORD` from Gradle properties or the environment. Release builds are unsigned unless those values are provided.

## License

MIT License — see [LICENSE](LICENSE).
