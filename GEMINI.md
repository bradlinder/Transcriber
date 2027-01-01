# GEMINI & AI AGENT DIRECTIVES (TRANSCRIBER / SCRIB)

This file defines mandatory engineering constraints for all AI coding agents working on this project.

## MANDATORY RULES

### 1. NO TOP-LAYER HACKS OR STRING HEURISTICS
* **NEVER** use hardcoded word lists, vocabulary dictionaries, regex heuristics, or string matching to solve audio timing, speaker diarization, or signal processing problems.
* All timing, speaker attribution, and segment boundary decisions MUST be grounded strictly in:
  1. Real neural token timestamps from ASR models (`token_timestamps`).
  2. Neural voiceprint embeddings (WeSpeaker CAM++).
  3. Short-Time Energy (STE) acoustic pause analysis.

### 2. LOW-LEVEL FIRST & PIPELINE INTEGRITY
* Fix issues at their lowest source layer (C++ NDK/JNI, raw PCM audio samples, or neural ASR token output) rather than patching top-level Kotlin wrappers.
* If low-level data (e.g. word-level timestamps) is needed in Kotlin, expose it cleanly from the C++ JNI bridge (`native_diarize.cpp` / `bridge.cmake` / `TranscribeLib.kt`).

### 3. NO PARAMETER DISTORTION OR ARTIFICIAL CHUNKING
* Do not distort neural model window parameters (e.g., shrinking 3s-6s voiceprint windows down to 2s) to bypass alignment issues, as this destroys voiceprint clustering accuracy on full-length recordings.

### 4. THOROUGH PLANNING & PRE-WRITE SANITY CHECK
Before editing core code, present a brief 3-bullet technical breakdown confirming:
1. The exact files and C++ / JNI layers being modified.
2. The underlying low-level mechanism being used.
3. An explicit confirmation that zero shortcuts or hardcoded word rules are involved.

### 5. AUTOMATIC VERSION BUMP, CHANGELOG & ROADMAP SYNC POLICY
* Every update, bug fix, or feature refinement MUST automatically increment the application version number with a point release (e.g., `versionCode 84` / `versionName '0.84'` -> `versionCode 85` / `versionName '0.85'`).
* Every release MUST automatically update and synchronize all four files in the same change:
  1. `app/build.gradle` (`versionCode` and `versionName`).
  2. `metadata/org.scrib.transcriber.yml` (append the new build block and update `CurrentVersion` / `CurrentVersionCode`).
  3. `CHANGELOG.md` (prepend a concise release entry at the top, ordered newest-first, documenting what shipped).
  4. `roadmap.md` (bump the `Current Release` version, update the archived completed-priority note, and remove completed items from the active backlog so `roadmap.md` stays focused on upcoming work).

### 6. NO UNILATERAL RECOVERY LOOPS — ASK USER IMMEDIATELY
* If an accidental file rollback, divergence, or loss occurs, **NEVER** enter speculative autonomous loops attempting to reverse-engineer, decompile, or scrape internal caches.
* Stop and pause immediately, state clearly to the user what happened, and ask for their guidance or a quick revert from IDE Local History / backups.

### 7. NO WEB APP / ZERO-MAINTENANCE KEEP-ALIVE STUB ONLY
* This repository is strictly a native Android application (`app/`). There is **no** web app.
* `package.json` and `scripts/aistudio-keepalive.mjs` exist solely as a zero-dependency port-`3000` health-check stub to stop the AI Studio preview monitor from firing auto-fix interruptions. They are ignored by Gradle/Android builds and read `versionName` dynamically from `app/build.gradle`.
* Agents MUST NOT add web frameworks, npm dependencies, Vite/HTML apps, or spend tokens maintaining a web preview unless the user explicitly asks for them in that turn.

### 8. INCREMENTAL MODULARIZATION OF LARGE FILES
* Do not append new screens, dialogs, or self-contained components to monolithic files (e.g., `ScribScreen.kt`, `DiarizationEngine.kt`, `ScribViewModel.kt`); place new cohesive units in their own focused `.kt` file within the same `org.scrib.transcriber` package.
* When a task requires editing a self-contained screen, dialog, or helper inside an existing large file, extract **only that touched unit** into its own file as part of the same tested change, preserving package and visibility (`internal` / `public`) to avoid call-site churn.
* **Guardrail:** NEVER opportunistically refactor or move unrelated working sections of a large file during an unrelated bug fix or feature update.


