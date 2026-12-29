# Changelog

## v1.2.0 (2026-12-27)

### Fixed (real-site testing)
- **john.fun/captcha-game grid CAPTCHAs:** the extension now detects the whole
  instruction + image grid as one pointer-model board (instead of OCR-ing each
  tile separately), waits for all tile images to load, de-duplicates model click
  points, clicks tiles with humanized myuri paths, clicks Verify and continues
  through levels. Verified reaching Level 2 in automated Chromium.
- **Google reCAPTCHA v2 demo:** checkbox iframe is clicked directly (with retry
  while the frame is still loading), never sent to the image model; the bframe
  challenge uses reCAPTCHA's dynamic 3x3 loop: select matching tiles, wait until
  clicked tiles are replaced and loaded (`rc-imageselect-dynamic-selected` gone),
  re-solve the new images, and click Verify only when no matches remain.
- **Text input targeting:** only `<input>`/`<textarea>` elements are treated as
  text targets (`Illegal invocation` fix) and the native value setter is guarded.

### Added
- **Human-like mouse movement in the Firefox and Chrome/Brave/Edge extensions.**
  Every click, multi-click, drag, slider and press-and-hold gesture now travels
  along CaptchaKraken's trained myuri human trajectories (served by the new
  local `POST /api/humanize` endpoint) with 125 Hz pointer reports, hover
  pauses, micro-jitter, Fitts-law timing, nearest-first target ordering and
  human-paced typing. When the local humanizer is unavailable (e.g. Android
  fallback), the extension uses a curved Bézier/tremor fallback.
- **Click-through CAPTCHA solving:** the extension now submits each round
  (Verify/Next/Skip/Continue/Submit buttons, localized SK/CZ/EN labels), waits
  for the widget response, detects a new board and keeps solving up to 4 rounds
  with alternative model answers (`avoid`) until the widget closes. Popup
  toggles for human-like mouse and auto-click rounds/Verify.
- Android app version 1.2.0 (same verified Midnight V2 4B Q4 pointer engine).

## v1.1.0 (2026-12-27)

### Changed
- **Android now runs the best public CaptchaKraken model: Midnight V2 4B Q4**
  (`CaptchaKraken/MidnightV2-4B-GGUF`, 3.42 GB, LGPL-3.0-only). The APK bundles a
  pinned arm64 `pointer_states` helper (llama.cpp b12819, static CPU build) and
  runs the pointer heads directly in Kotlin (`PointerHeads.kt`, verified against
  the upstream Python reference packed decision vector). Handles clicks, grids,
  drags, sliders, hold and animated challenges fully on-device, with a 38 MB
  Apache-2.0 PP-OCRv6 ONNX model automatically downloaded as the text-CAPTCHA
  path. APK shrinks to 27 MB (arm64-v8a).
- Parallel chunked model downloads (8 connections, resumable chunks) in Android.
- Foreground service keeps the local browser API and in-flight inference alive
  when the app is backgrounded; loopback API survives Activity recreation.

### Fixed
- ONNX Runtime 1.32 telemetry provider removed and telemetry explicitly disabled.

## v1.0.0 (2026-12-27)

### Added
- **100% offline CAPTCHA decoder for Linux, Windows, macOS and Android.**
- **Desktop model:** CaptchaKraken Midnight V2 4B Q4 (the best public pointer model
  on Hugging Face, LGPL-3.0-only) downloaded automatically on first launch with
  pinned URL, SHA-256 and resumable Range download. Handles clicks, grids, drags,
  sliders, typed text and animated challenges via local llama.cpp (`pointer_states`).
  Lighter Twilight V2 2B Q4 option included.
- **Android app (`app.captchadecoder`):** downloads CaptchaOCR PP-OCRv6 Medium ONNX
  (Apache-2.0, Hugging Face) automatically on first launch in a foreground service,
  verifies SHA-256, and decodes text CAPTCHAs on-device with ONNX Runtime 1.32.0
  (ONNX Runtime telemetry provider removed and explicitly disabled). Share-sheet
  intake, image picker, clipboard copy, and local loopback browser API on
  `127.0.0.1:8790–8794`.
- **Firefox and Chrome/Brave/Edge extensions:** Manifest V3, auto-detect captcha
  images and CAPTCHA iframes, capture only the challenge region, solve through the
  local app, fill text inputs or apply click/drag/slide/hold actions inside frames.
  Zero cloud endpoints; UI popup with auto-solve toggle, model status and download.
- **Loopback-only API** with strict CORS (extension origins + loopback only),
  payload limits and no request logging of images/answers.
- **Signed Android release APK** (RSA-4096 keystore, APK Signature Scheme v2) and
  GitHub Actions release workflow building desktop packages, extensions and signed
  APKs for every `v*` tag.
- Linux/macOS/Windows installers, PyInstaller packaging, AppImage/DMG/portable ZIP
  build definitions, `zapstore.yaml`, unit tests for registry, downloads, API,
  extension packaging, CTC decoding, Android preprocessing and model registry.
