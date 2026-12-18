# Skydive Fold 2.0 — Autonomous Android OS Agent

A **100% non-root**, real-time multimodal autonomous AI OS agent for Android (Kotlin + Jetpack Compose), engineered for the **Samsung Galaxy Z Fold 7** (Android 11–16 / One UI 8) and compatible with modern `arm64-v8a` Android phones.

> **No root. No PC tether. No MediaProjection screen-cast popup.**
> Powered by official Android `AccessibilityService` APIs, offline Sherpa-ONNX wake-word detection, Gemini Live full-duplex voice + vision, Dual-Brain reasoning, and an on-device SQLite Skill Library.

---

## Download & Try (APK)

Download the pre-built Release APK from the **[Releases](https://github.com/dafaaifiando/skydive-fold/releases)** tab (`SkydiveFold-2.0.0-arm64-release.apk`).

---

## What Makes Skydive Fold 2.0 Different

Most mobile AI agent demos stop at slow, single-tap screenshot loops. **Skydive Fold 2.0** adds OS-level precision, speed, and safety features designed for everyday real-world use:

- **5-Color Multi-Cursor Batch + True 2-Finger Multi-Touch (`pinch_zoom`)**  
  Executes 2–5 coordinated on-screen actions in one turn using distinct numbered cursors (`#1 Cyan` → `#5 Violet`) with `<15 ms` Zero-Blindness inter-step checks, plus real simultaneous 2-finger pinch-to-zoom on Maps, Gallery, Camera, and Stories.
- **Native Foldable Split-Screen Control (Galaxy Z Fold 7 8.0")**  
  Reads up to 130 UI elements across **both** multi-window panes simultaneously and scrolls/interacts with `left` or `right` panes independently.
- **Pre-Tap Live Lock-On (`<12 ms`) + Semantic Target Guard + Zero-Inertia Scroll Brake**  
  Kills scroll fling inertia with a two-stage brake stroke and re-verifies the exact live coordinates milliseconds before finger contact — if a contact or product card shifts or scrolls off-screen, Sky re-locks or safely aborts instead of mis-tapping the wrong item.
- **Offline Neural Wake Word (`"Hey Sky"`) + Full-Duplex Live Barge-In**  
  Runs **Sherpa-ONNX** completely on-device without requesting `AudioFocus` (YouTube, TikTok, and Spotify keep playing uninterrupted), streams voice + change-driven 768px Set-of-Mark frames over Gemini Live WebSocket, supports instant mid-sentence barge-in, and stays quiet during routine actions (**Silent Action Mode**).
- **Dual-Brain (System 1 + System 2) + Permanent Dynamic Skill Library**  
  System 1 handles fast voice & UI execution (`<400 ms`), while System 2 (`consult_deep_brain` via Gemini Deep Thinking / GLM-5.4 / OpenRouter) kicks in only for complex multi-app reasoning — paired with a local SQLite Skill Library, 1-hour Working Scratchpad, and cross-session Auto-Summarizer.
- **On-Device Privacy Shield + 2-Tier Smart Safety Gate**  
  Automatically redacts passwords, OTPs, credit card numbers, and API keys *before* screenshots or text leave the phone. Outbound actions (`Send` / `Post`) show a 120Hz 3-second voice-cancellable Auto-Countdown Pill (`"Cancel"` anytime); financial/destructive actions (`Pay` / `Checkout` / `Delete`) require explicit confirmation. Includes 1-tap **m-Banking Mode** (cleanly disables Accessibility via `disableSelf()` while banking).

---

## Architecture Overview

```text
Offline Wake Word (Sherpa-ONNX, 0 AudioFocus)
        │
        ▼
┌──────────────────────────────────────────────────────────┐
│  Layer 0: Local Fast-Path (<250ms, $0)                   │
│  Volume, Torch, Camera, Deep Links, Calc, App Launch     │
├──────────────────────────────────────────────────────────┤
│  Live Multimodal Loop (Gemini Live WebSocket)            │
│  • 16kHz PCM mic + Hardware AEC + Adaptive Barge-In      │
│  • Change-driven 768px Set-of-Mark + 130-node UI Tree    │
│  • Pre-Tap Live Lock-On + CTA Semantic Target Guard      │
├──────────────────────────────────────────────────────────┤
│  System 2 Escalation & 3-Tier Memory (SQLite WAL)        │
│  • Deep Brain Advisor (Gemini / GLM-5.4 / OpenRouter)    │
│  • Permanent User-Taught Skills + Auto-Summarizer        │
└──────────────────────────────────────────────────────────┘
```

---

## Quick Setup (Android 11–16 / Samsung One UI 8)

1. Install **`SkydiveFold-2.0.0-arm64-release.apk`** from [Releases](https://github.com/dafaaifiando/skydive-fold/releases).
2. Open **Skydive Fold → Settings**, paste your **Google Gemini API Key** (free tier works for Gemini Live! Optional: add GLM-5.4 / OpenAI / OpenRouter keys for fallback/deep reasoning), and pick your speech language (**English (US)** or **Bahasa Indonesia**).
3. On **Control**, enable:
   - **Accessibility Service** (`Skydive Fold`) — unlocks background `takeScreenshot()` vision, touch gestures, and the floating Orb with zero screen-sharing notification icon.
   - **Microphone** (and **Notifications** on Android 13–16).
   - *(Samsung One UI 8 note: if Accessibility shows "Restricted setting", tap **App Info → ⋮ (top-right) → Allow restricted settings**, then enable Accessibility.)*
4. Tap the floating **Sky Orb** (or enable **Wake Word `"Hey Sky"`** in Settings) and start talking!

---

## Safety & Hardware Controls

- **Volume Down (Kill Switch):** Cancels an active confirmation pill or immediately stops an in-progress autonomous action.
- **Voice Stop / Snooze:** Say `"Stop listening"`, `"Sleep"`, or `"Pause 5 minutes"`.
- **1-Tap m-Banking Safe Mode:** Auto-hides Orb and cleanly pauses Accessibility for strict banking apps.

---

## Build From Source

Requirements: **JDK 21** + **Android SDK (API 36)** (Android Studio Ladybug/Meerkat+ or Gradle 8.14+).

```bash
git clone https://github.com/dafaaifiando/skydive-fold.git
cd skydive-fold
# Set ANDROID_HOME or create local.properties with sdk.dir=...
gradle testDebugUnitTest assembleRelease
```

The signed release APK will be generated at `app/build/outputs/apk/release/app-release.apk`.

---

## License

MIT License — see [LICENSE](LICENSE).
