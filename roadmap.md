# Transcriber — Product Vision & Development Roadmap

## 1. Product Vision
Transcriber is an offline-first, privacy-focused Android application designed for field reporters, journalists, researchers, and content creators. It provides private, high-accuracy, on-device speech-to-text transcription and speaker diarization for `.wav`, `.mp3`, `.m4a`, `.ogg`, and `.flac` audio recordings without sending audio to external servers.

---

## 2. Current Release (`v0.86`)
- **Native C++ & ONNX Engines:** On-device ASR via `transcribe.cpp` / `whisper.cpp` / `ggml` (plus optional `sherpa-onnx` in `max` builds) and speaker diarization via WeSpeaker CAM++ ONNX.
- **Readable Transcript Formatting:** Sentence-boundary paragraph breaking (configurable 20–200 word threshold), `[MM:SS]` / `[HH:MM:SS]` time markers, optional accessible speaker colorization, and OpenXML `.docx` export alongside `.txt`, `.srt`, `.vtt`, and `.lrc`.
- **Completed Release History:** All completed milestones (Priorities 1–61, 65–66) have been archived in [`CHANGELOG.md`](CHANGELOG.md).

---

## 3. Environment Guidance (`AI Studio` vs. `Antigravity`)
Use these tags when picking up upcoming roadmap items:
- **`AI Studio OK`** — Safe to implement, compile, and verify directly in AI Studio (pure Kotlin/XML logic verifiable via `gradle :app:testDebugUnitTest`).
- **`AI Studio OK (verify in CI/device)`** — Safe to write and unit-test in AI Studio, but requires final verification on a real Android device, in Antigravity, or via GitHub Actions CI (e.g., Compose UI checks or `max`/`remote` variant builds that need `app/libs/sherpa-onnx.aar`).
- **`Antigravity Recommended`** — Best completed locally in Antigravity / Android Studio with access to a real phone/emulator, Android NDK / `transcribe.cpp`, `sherpa-onnx.aar`, or local `release.keystore` (e.g., hardware audio capture/playback, Android 15 foreground service lifecycles, Android Keystore APIs, or release signing).

*(Note: Incremental modularization of large files such as `ScribScreen.kt` and `DiarizationEngine.kt` is handled continuously via `GEMINI.md` Rule 8 rather than as a standalone refactor. High-risk/low-benefit items such as release R8 shrinking are intentionally excluded.)*

---

## 3b. One-Time PC Setup: Sync Local Signing Key to GitHub Releases
GitHub Actions builds (`build-apk.yml` / `release.yml`) fall back to a random ephemeral key unless your local `app/release.keystore` is saved as a repository secret—which causes Android to show **"App not installed"** when installing a GitHub APK over an existing local or prior CI install.

Run one of the commands below in your local repo root on your PC to copy the Base64-encoded keystore to your clipboard, then paste it into **GitHub → Settings → Secrets and variables → Actions → New repository secret** named **`SIGNING_KEYSTORE_B64`**:

- **Windows PowerShell:**
  ```powershell
  [Convert]::ToBase64String([IO.File]::ReadAllBytes("app\release.keystore")) | Set-Clipboard
  ```
- **macOS:**
  ```bash
  base64 -i app/release.keystore | tr -d '\n' | pbcopy
  ```
- **Linux / Git Bash:**
  ```bash
  base64 -w 0 app/release.keystore
  ```
*(If your local `app/release.keystore` uses non-default credentials instead of `scrib_release` / `scrib_release_pass`, also add optional GitHub secrets `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD`. Keep a safe local backup of `app/release.keystore`, since GitHub Secrets are write-only.)*

---

## 4. Upcoming Improvements Backlog (Ranked by Benefit vs. Risk)

### Phase 1: Quick Wins (High Immediate Value, Minimal Risk)
- [ ] **Priority 62 — Android 15 Foreground Service Timeout & Notification Cancel** `[Antigravity Recommended]`
  - Implement `onTimeout()` in `TranscriptionForegroundService` and add a Cancel action directly in the progress notification.
  - *Environment note:* Requires testing real foreground notification actions and Android 14/15 service lifecycle behavior on a device or emulator.
- [ ] **Priority 63 — Voice Recorder Pause/Resume** `[Antigravity Recommended]`
  - Add native `MediaRecorder.pause()` / `resume()` controls to the built-in recorder screen.
  - *Environment note:* Requires real microphone hardware testing to verify paused/resumed AAC output and elapsed timer state.

### Phase 2: Core Accuracy, Speed & Hardening
- [ ] **Priority 64 — Diarization ONNX Caching & Adaptive Threading** `[AI Studio OK (verify in CI/device)]`
  - Cache the WeSpeaker CAM++ `OrtSession`, align thread count with `CpuConfig.preferredThreadCount`, and reuse scratch buffers with `DecodedAudio.readSlice`.
  - *Mitigation:* Synchronize session access, release/recreate cleanly on model path changes or low-memory callbacks, and verify identical embeddings against existing diarization unit tests (benchmark runtime speed on a real device).
- [ ] **Priority 67 — Lazy Transcript History Index & Cross-Transcript Search** `[AI Studio OK (verify in CI/device)]`
  - Store a lightweight metadata index for instant Transcripts tab loading, enabling global search and batch export/delete across saved transcripts.
  - *Mitigation:* Keep existing `files/history/*.json` files as the source of truth and auto-rebuild the index if missing or out of sync so existing saved transcripts remain 100% backward-compatible.
- [ ] **Priority 68 — Download Checksums & Remote Credential Hardening** `[Antigravity Recommended]`
  - Add SHA-256 verification for catalog model downloads, restrict cleartext `http://` endpoints to local/private networks, encrypt stored remote API keys with Android Keystore, and move release keystore passwords in `app/build.gradle` to environment/local properties.
  - *Mitigation:* Preserve existing `release.keystore` CI/local fallback behavior so APK upgrade signatures never break, and migrate existing plain-text endpoint keys seamlessly on first read.
  - *Environment note:* Needs real device verification for Android Keystore encryption and local/CI verification with your actual `release.keystore` and `max`/`remote` builds.
- [ ] **Priority 69 — Opt-In External AIDL Service Access** `[Antigravity Recommended]`
  - Gate the exported `TranscriptionService` behind a user setting or permission check so unauthorized local apps cannot silently trigger transcription or remote API usage.
  - *Mitigation:* Expose as an explicit toggle/permission with clear UX messaging so intentional third-party OpenTranscribe integrations can still be enabled without breaking.
  - *Environment note:* Requires device/emulator testing of AIDL binder binding and permission enforcement.

### Phase 3: Major Workflow Features
- [ ] **Priority 70 — Synchronized Audio Playback & Tap-to-Seek** `[Antigravity Recommended]`
  - Add an optional in-app audio mini-player tied to `[MM:SS]` timestamps so users can tap any paragraph or sentence to hear and verify the original audio.
  - *Mitigation:* Place playback UI in its own focused file (`GEMINI.md` Rule 8), manage audio focus and `MediaPlayer` release cleanly across lifecycle changes, and make source audio retention opt-in/bounded so storage does not grow unbounded.
  - *Environment note:* Needs real-device audio focus, playback seeking, and interactive Compose UI testing.
- [ ] **Priority 71 — Re-Run Diarization Without Re-Transcribing** `[Antigravity Recommended]`
  - Retain audio/timestamp references for recent sessions so speaker count or sensitivity changes only re-run fast CAM++ clustering.
  - *Mitigation:* Guard cleanly when source audio is no longer accessible (gracefully disabling re-diarization) and preserve the user's undo stack before applying new speaker assignments.
  - *Environment note:* Best built and tested on-device with real multi-speaker recordings across both `scrib` and `max` builds.
- [ ] **Priority 72 — Checkpointed Transcription & Persistent Batch Queue** `[Antigravity Recommended]`
  - Persist `BatchQueueManager` state and per-window progress checkpoints so long multi-hour jobs can resume after interruption.
  - *Mitigation:* Write checkpoints atomically, validate that the source file/model still match on resume, and clean up stale checkpoint files upon completion or cancellation.
  - *Environment note:* Spans both GGML and Sherpa engines plus OS process-death recovery testing on a real device.
- [ ] **Priority 73 — Optional Saved Speaker Voiceprints** `[Antigravity Recommended]`
  - Allow enrolling known speaker embeddings for automatic speaker naming across interviews.
  - *Mitigation:* Treat enrolled embeddings as a separate post-clustering or threshold-gated matching step (never distorting core 3s–6s CAM++ window parameters or forcing weak matches on unknown speakers).
  - *Environment note:* Requires real-world multi-interview voice testing and threshold tuning on-device.

---

## 5. Project Architecture & Directory Structure

```
Transcriber/
├── CHANGELOG.md
├── GEMINI.md
├── PROJECT_GOALS.md
├── roadmap.md
└── app/src/main/
    ├── AndroidManifest.xml
    └── kotlin/org/scrib/transcriber/
        ├── MainActivity.kt
        ├── ScribScreen.kt
        ├── ScribViewModel.kt
        ├── Transcript.kt
        ├── DiarizationEngine.kt
        ├── AcousticAligner.kt
        ├── AudioDecoder.kt
        ├── DocxExporter.kt
        ├── ModelCatalog.kt
        └── ModelManager.kt
```
