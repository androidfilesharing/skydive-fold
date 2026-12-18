# Skydive Fold 3.0 — Unified Autonomous Android OS Agent

A **100% non-root**, Dual-Engine autonomous AI OS agent for Android (Kotlin + Jetpack Compose), engineered for the **Samsung Galaxy Z Fold 7** (Android 11–16 / One UI 8) and compatible with modern `arm64-v8a` Android phones.

> **Voice Shell + Frontier Autonomous GUI Agent + Optional Shizuku Turbo.**
> Zero root. Zero PC tether. Zero MediaProjection screen-cast popup.

---

## Download & Try (APK)

Download the pre-built Release APK from the **[Releases](https://github.com/dafaaifiando/skydive-fold/releases)** tab (`SkydiveFold-3.0.0-arm64-release.apk`).

---

## What's New in Skydive Fold 3.0

Skydive Fold 3.0 solves the core limitation of native-audio mobile agents by **decoupling ultra-fast conversational voice from high-IQ multi-step GUI execution** — inspired by **AutoGLM**, **Mobile-Agent-v3**, **DroidRun**, and **UI-TARS**:

- **Dual-Engine Architecture (Voice Shell ↔ Async Frontier GUI Agent)**  
  - **Voice Shell (Gemini Live WebSocket):** Handles natural two-way voice conversation (`<400 ms`), visual Q&A, and instant 1-step commands (`open_app`, volume, scroll, torch, pinch-zoom).
  - **Autonomous Frontier Agent (`delegate_autonomous_task`):** Multi-step, cross-app, creative, shopping, messaging, and complex workflows run asynchronously in a dedicated **Observe → Plan → Act → Reflector Self-Verify** loop powered by **Z.ai GLM-5.4** (Split-Brain auto-routing when configured!) or **Gemini 3.5/3.8 / OpenAI / OpenRouter / UI-TARS**.
  - **Always-Live Voice Steering & Instant Barge-In:** While the Autonomous Agent works, Gemini Live stays connected — speak `"pilih warna hitam aja"` to steer mid-flight, `"udah sampai mana?"` for live status, or `"stop"` / `"batal"` (or Volume Down / 1-tap Orb) to cancel ONLY the task without closing your voice session!
- **1080px HD Dual Grounding (SoM + Precision Pixel) + Perceptual Canvas Tracking**  
  - Autonomous steps capture **1080px HD** frames with **2D SoM badge collision avoidance** (never hides small icons on Instagram Story/TikTok/WebView toolbars) and **0..1000 coordinate ruler ticks** on sparse canvases (`nodes < 8`).
  - Supports pure pixel-grounded typing (`type_xy`), `press_key` (`enter`/`del`/`paste`/`select_all`), `scroll_and_find`, `wait_for_screen`, `ask_user`, and **64-bit perceptual dHash** change detection on custom canvases/filters/games.
  - **Reflector Self-Verification + Auto System-2 Stuck Recovery:** Intercepts premature `"done"` exits if plan items remain unchecked, automatically consults `DeepBrainAdvisor` after 2 unchanged screens, and feeds clean unmarked HD frames to optional UI-TARS 1.5 fallback.
- **Optional Shizuku Zero-Root Turbo Accelerator (`dev.rikka.shizuku:13.1.5`)**  
  - Uses a clean `UserService` AIDL (`ParcelFileDescriptor` pipe for zero Binder `TransactionTooLargeException`, allowlisted `ProcessBuilder` args — zero `sh -c` injection!).
  - Unlocks **0-throttle `screencap`** (tripling Live Vision refresh speed from `1080 ms` → `380 ms`), WebView/Game/PackageInstaller touch & Unicode `KEYCODE_PASTE` typing fallback, and **1-step direct OS toggles** (Wi-Fi, Bluetooth, Mobile Data, Brightness, Auto-Rotate, DND, Dark Mode).
  - **100% optional & gracefully falls back to pure AccessibilityService** when Shizuku is absent or stopped — with strict **Banking Privacy Exclusion**.
- **5-Color Multi-Cursor Batch + True 2-Finger Multi-Touch (`pinch_zoom`) + Z Fold 7 Split-Screen**  
  - Coordinated 2–5 cursor batches (`#1 Cyan` → `#5 Violet`) with `<15 ms` Zero-Blindness checks, simultaneous 2-finger pinch-to-zoom, independent `left`/`right` Split-Screen scrolling, Pre-Tap Live Lock-On, Zero-Inertia Scroll Brake, offline **Sherpa-ONNX** wake word (`"Hey Sky"`), on-device **Privacy Shield**, 2-tier Smart Safety Gate, and 1-tap **m-Banking Safe Mode**.

---

## Architecture Overview

```text
Offline Wake Word (Sherpa-ONNX, 0 AudioFocus)
        │
        ▼
┌──────────────────────────────────────────────────────────────────────┐
│  VOICE SHELL: Gemini Live Bidi WebSocket (16kHz Mic + 24kHz Voice)   │
│  • Instant 1-step tools (open_app, scroll, volume, pinch_zoom, Q&A)  │
│  • Non-blocking async delegation: delegate / steer / status / cancel │
└───────────────────────────────┬──────────────────────────────────────┘
                                │ (Live stays wide-open for barge-in!)
                                ▼
┌──────────────────────────────────────────────────────────────────────┐
│  FRONTIER AUTONOMOUS AGENT LOOP (Split-Brain: GLM-5.4 / Gemini 3.5+) │
│  • 1080px HD Vision + 2D De-Overlapped SoM + 0..1000 Pixel Grounding │
│  • Rich Episodic Trace + Reflector Pre-Done Audit + DeepBrain Rescue │
│  • 5-Color Multi-Cursor + Pre-Tap Lock-On + 2-Tier Safety Gate       │
└───────────────────────────────┬──────────────────────────────────────┘
                                │
        ┌───────────────────────┴───────────────────────┐
        ▼                                               ▼
┌─────────────────────────────┐         ┌──────────────────────────────┐
│ Android AccessibilityService│◄───────►│ Optional Shizuku UserService │
│ (100% First-Class Default)  │Fallback │ (0-Throttle Screencap, Input,│
│ UI Tree, Gestures, Overlay  │         │  Direct Wi-Fi/BT/Brightness) │
└─────────────────────────────┘         └──────────────────────────────┘
```

---

## Quick Setup (Android 11–16 / Samsung One UI 8)

1. Install **`SkydiveFold-3.0.0-arm64-release.apk`** from [Releases](https://github.com/dafaaifiando/skydive-fold/releases).
2. Open **Skydive Fold → Settings**:
   - Paste your **Google Gemini API Key** (powers Gemini Live Voice Shell + `gemini-3.5-flash-lite` REST fallback).
   - *(Recommended for Maximum IQ)* Also paste a **Z.ai GLM-5.4 API Key** (or OpenAI / OpenRouter key) — **Split-Brain Mode** automatically pairs Gemini Live Voice with GLM-5.4 Autonomous GUI Execution!
   - *(Optional Performance Turbo)* If you use **Shizuku**, start Shizuku and tap **Izinkan Shizuku** in Settings for 0-throttle vision, WebView/game typing, and direct OS hardware toggles.
3. On **Control**, enable **Accessibility Service** (`Skydive Fold`), **Microphone**, and **Notifications**.
   - *(Samsung One UI 8 note: if Accessibility shows "Restricted setting", tap **App Info → ⋮ (top-right) → Allow restricted settings**, then enable Accessibility.)*
4. Tap the floating **Sky Orb** (or enable offline Wake Word `"Hey Sky"`) and give any natural single-step or multi-step command!

---

## Build From Source

Requirements: **JDK 21** + **Android SDK (API 36)** (Gradle 8.14+).

```bash
git clone https://github.com/dafaaifiando/skydive-fold.git
cd skydive-fold
# Set ANDROID_HOME or create local.properties with sdk.dir=...
gradle testDebugUnitTest assembleRelease
```

---

## License

MIT License — see [LICENSE](LICENSE).
