# Changelog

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
