# Transcriber — Product Vision & Development Roadmap

## 1. Product Vision
Transcriber is an offline-first, privacy-focused Android application designed for field reporters, journalists, researchers, and content creators. It provides private, high-accuracy, on-device speech-to-text transcription and speaker diarization for `.wav`, `.mp3`, `.m4a`, `.ogg`, and `.flac` audio recordings without sending audio to external servers.

---

## 2. Current Release (`v0.96`)
- **Native C++ & ONNX Engines:** On-device ASR via `transcribe.cpp` / `whisper.cpp` / `ggml` (plus optional `sherpa-onnx` in `max` builds) and speaker diarization via WeSpeaker CAM++ ONNX.
- **Readable Transcript Formatting:** Sentence-boundary paragraph breaking (configurable 20–200 word threshold), `[MM:SS]` / `[HH:MM:SS]` time markers, optional accessible speaker colorization, and OpenXML `.docx` export alongside `.txt`, `.srt`, `.vtt`, and `.lrc`.
- **Completed Release History:** All completed milestones (Priorities 1–73) have been archived in [`CHANGELOG.md`](CHANGELOG.md).

---

## 3. Environment Guidance (`AI Studio` vs. `Antigravity`)
Use these tags when picking up upcoming roadmap items:
- **`AI Studio OK (verify in CI/device)`** — Pure Kotlin/XML/workflow logic safe to write in AI Studio, with final Gradle compilation and `:app:testDebugUnitTest` verification run in Antigravity or GitHub Actions CI.
- **`Antigravity Recommended`** — Best completed locally in Antigravity / Android Studio with Gradle, a real phone/emulator, Android NDK / `transcribe.cpp`, `sherpa-onnx.aar`, or local `release.keystore` (e.g., interactive Compose UI, Android SAF pickers, hardware audio capture/playback, Android Keystore APIs, or release signing).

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
- **Priority 74 — Redo Support Alongside Undo (`AI Studio OK (verify in CI/device)`):** Add a Redo stack and toolbar button next to Undo in `FullScreenTranscriptScreen` (for both live and history transcripts), clearing the redo stack whenever a new edit is applied.
- **Priority 75 — Playback Speed Toggle (`0.75x` / `1x` / `1.25x` / `1.5x` / `2x`) (`Antigravity Recommended`):** Expose native `MediaPlayer.playbackParams` speed control in `AudioPlaybackController.kt` and add a compact speed pill in `AudioMiniPlayerBar.kt` for faster review of long interviews.
- **Priority 76 — Saved Voiceprints as Quick-Pick Speaker Chips (`AI Studio OK (verify in CI/device)`):** Surface enrolled voiceprint profile names alongside speakers already present in the current transcript inside `SpeakerActionDialog` and `AllSpeakersRenameDialog` so recurring hosts/reporters can be assigned in one tap.
- **Priority 77 — Three-Scope Speaker Rename ("This & Following") & Merge With Previous Speaker (`AI Studio OK (verify in CI/device)`):** Inspired by RTVS3 `speaker_editing_mixin.py`, add a *"This & Following"* (`subsequent`) scope in `SpeakerActionDialog` for mid-recording speaker drift, and update label removal to cleanly absorb a false speaker break into the preceding speaker's block instead of leaving an unlabeled gap.

### Phase 2: Audio Review & Surgical Speaker Editing
- **Priority 78 — Play-Snippet Audio Preview Inside "Rename Speakers" (`Antigravity Recommended`):** Add a compact `▶` preview button next to each speaker row in `AllSpeakersRenameDialog` that plays that speaker's longest clean turn directly from retained/source audio so users can identify and name every speaker in one pass.
- **Priority 79 — Auto-Scroll ("Follow Audio") Toggle (`Antigravity Recommended`):** Add an opt-in Follow Audio toggle to `AudioMiniPlayerBar` / `FullScreenTranscriptScreen` that keeps the active highlighted turn block scrolled into view during playback and pauses auto-scrolling automatically when the user scrolls manually.
- **Priority 80 — Split Merged Speaker Turn at Word Boundary (`AI Studio OK (verify in CI/device)`):** Leverage persisted neural `TimedWord` timestamps to add a *"Split Speaker Here"* word-picker action in Paragraph Options, cleanly splitting a merged turn into two speaker blocks with accurate word-level start/end timestamps.

### Phase 3: Voiceprints & Glossary Continuity
- **Priority 81 — Voiceprint JSON Import/Export & Profile Metadata (`Antigravity Recommended`):** Add SAF `.json` export/import in *Manage Voiceprints* (`VoiceprintsSettingCard.kt` / `VoiceprintStore.kt`) for device-to-device backups of enrolled hosts/reporters, and surface the stored `sourceMedia` and editable `notes` fields in the management dialog.
- **Priority 82 — RTVS3-Compatible Terminology Glossary With CSV/JSON Import & Export (`Antigravity Recommended`):** Upgrade `Dictionary.kt` from legacy Russian-commented defaults to an English-friendly `source -> preferred` glossary matching RTVS3 `terminology.py`, with CSV/JSON import & export and optional auto-addition of custom speaker names.

### Phase 4: Branding, Store Metadata & Asset Polish
- **Priority 83 — User-Facing Copy, Translations & Store/Repo Metadata (`AI Studio OK (verify in CI/device)`):** Replace remaining `"Scrib"` mentions with `"Transcriber"` across the 10 non-English `app/src/main/res/values-*/strings.xml` and 9 `app/src/endpoint/res/values-*/strings.xml` files (preserving the GPLv3 fork attribution in `about_fork_note`), refresh outdated English `values/strings.xml` copy (`privacy_short`, `about_engine_b` for opt-in AIDL, and `about_diarization_b` covering audio playback, re-diarization, and saved voiceprints), and update `fastlane/metadata/android/*/`, `metadata/org.scrib.transcriber.yml`, and `README.md` titles, descriptions, and links.
- **Priority 84 — Secondary Launcher Icons & Repository Brand Assets (`Antigravity Recommended`):** Align remaining variant icons and repo artwork (`ic_launcher_remote_foreground.xml` / `ic_launcher_remote_background.xml`, `mipmap-*/ic_launcher_max*`, and `/images/icon*.png|.svg`) with Transcriber's current launcher icon (`ic_launcher_foreground.xml` / `ic_launcher_background.xml`) and refresh store graphics if publishing.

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
