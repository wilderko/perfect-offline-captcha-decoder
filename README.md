# Perfect Offline Captcha Decoder

**100% offline CAPTCHA decoding for Android, Linux, Windows and macOS — plus Firefox and Chrome/Brave/Edge extensions.**

Na prvom spustení si aplikácia stiahne model z Hugging Face, overí SHA-256 a potom už beží úplne offline. Žiadne obrázky, CAPTCHA výzvy ani odpovede neopúšťajú zariadenie.

## Modely (Hugging Face)

| Platforma | Model | Licencia | Veľkosť | Prečo |
|---|---|---|---|---|
| Linux / Windows / macOS | **CaptchaKraken Midnight V2 4B Q4** (`CaptchaKraken/MidnightV2-4B-q4` + GGUF) | LGPL-3.0-only | ~3.4 GB (stiahne sa po inštalácii) | Najlepší verejne dostupný CaptchaKraken pointer model na Hugging Face (84 % end-to-end na 298 kind×client testoch, 75 % na 1 067 reálnych boardoch). Zvládne klik, grid, drag, slider, text aj animované výzvy. |
| Linux / Windows / macOS (ľahší variant) | **CaptchaKraken Twilight V2 2B Q4** | LGPL-3.0-only | ~2.0 GB | Menší model pre slabšie stroje alebo pomalé pripojenie. |
| Android | **CaptchaKraken Midnight V2 4B Q4** (`CaptchaKraken/MidnightV2-4B-GGUF`) + **PP-OCRv6 Medium ONNX** pre text | LGPL-3.0-only / Apache-2.0 | ~3.42 GB + 38 MB | Rovnaký najlepší verejný CaptchaKraken model ako na desktope, na telefóne cez arm64 llama.cpp `pointer_states` + Kotlin pointer heads; textové CAPTCHA rieši rýchly ONNX OCR model. |

Všetky súbory majú v `captchadecoder/model_registry.py` (a v Android `ModelRegistry.kt`) pinnutú URL, SHA-256, veľkosť a licenciu. Nič sa neprijíma bez zhody hashu. Modely sa **nedodávajú v balíku** — sťahujú sa až po inštalácii / prvom spustení.

> Desktop runtime je postavený na knižnici `captchakraken==5.4.0` (LGPL-3.0, nainštalovaná ako samostatná závislosť) a llama.cpp helperi `pointer_states` z pinnej verzie `pointer-states-b12819`. Android používa ONNX Runtime 1.32.0; jeho voliteľný telemetry provider je z manifestu odstránený a `setTelemetry(false)` je volané pred načítaním session.

## Rýchla inštalácia

### Linux
```bash
curl -fsSL https://raw.githubusercontent.com/wilderko/perfect-offline-captcha-decoder/main/linux/install.sh | bash
```
Alebo zo zdrojov: `./linux/install-linux-app.sh` (vytvorí venv a nainštaluje závislosti).
Pri prvom spustení sa automaticky stiahne model (~3.8 GB) a potom beží 100 % offline.

### Windows
Stiahnite `perfect-offline-captcha-decoder-windows-x64-portable.zip` z GitHub Releases a rozbaľte; dvojklik na `CaptchaDecoder.bat` (alebo `PerfectOfflineCaptchaDecoder.exe` v portable balíku). Všetko zostáva v priečinku `data\`.
Alebo zo zdrojov:
```powershell
powershell -ExecutionPolicy Bypass -File .\windows\install-windows.ps1
```

### macOS
Stiahnite `.dmg`, presuňte `Perfect Offline Captcha Decoder.app` do `/Applications` a otvorte (pravý klik → Open pri nepodpísanej open-source aplikácii).
Alebo zo zdrojov: `./macos/install-macos.sh` (vytvorí venv, `.app` bundle, ad-hoc podpíše a spustí smoke test).

### Android
Stiahnite signed APK z GitHub Releases:
- `perfect-offline-captcha-decoder-v1.2.0-arm64-v8a.apk` (odporúčané, ~46 MB, moderné telefóny)
- `perfect-offline-captcha-decoder-v1.2.0-universal.apk` (všetky ABI)

Po inštalácii aplikácia sama spustí foreground service a stiahne **CaptchaKraken Midnight V2 4B Q4** (`Pointer-4B-Q4_K_M.gguf`, `mmproj-Pointer-4B-F16.gguf`, `pointer_heads.safetensors`, ~3.42 GB) a následne 38 MB textový model PP-OCRv6 Medium z Hugging Face, všetko s overením SHA-256. Model beží lokálne cez arm64 `pointer_states` (llama.cpp b12819) a pointer heads v Kotline; textové CAPTCHA rieši ONNX Runtime. Podporuje výber obrázka, zdieľanie obrázka cez Android Share Sheet, kopírovanie výsledku a lokálne HTTP API `http://127.0.0.1:8790–8794` pre rozšírenia prehliadača. APK (arm64-v8a, 27 MB) je podpísané RSA-4096 kľúčom (APK Signature Scheme v2); certifikát SHA-256:
`b8387b80b554a6563de2742e3d6ff5f89500f5b63eab92a014daa009f0b4b7f3`.

### Firefox a Chrome/Brave/Edge rozšírenie
Balíky sú v Releases:
- `perfect-offline-captcha-decoder-firefox-extension-v1.2.0.xpi` → Firefox / LibreWolf / Firefox Android (AMO)
- `perfect-offline-captcha-decoder-chrome-extension-v1.2.0.zip` → Chrome / Brave / Edge / Vivaldi (Chrome Web Store alebo Developer mode → Load unpacked)

Rozšírenie samo deteguje CAPTCHA obrázky a CAPTCHA iframe (reCAPTCHA, hCaptcha, Turnstile a i.), odfotí iba výrez výzvy, pošle ho na lokálnu aplikáciu cez `127.0.0.1` a vyplní text alebo vykoná klik/drag/slide/hold akcie v rámci frame. Žiadny cloud endpoint v kóde neexistuje. V popupe je prepínač automatického riešenia, stav modelu, tlačidlo na stiahnutie modelu a manuálne „Solve this page".

## Lokálne API (iba loopback)

`POST /api/solve` s JSON `{"image": "<base64 PNG/JPG>", "text_mode": false, "avoid": []}` → vráti `{"ok": true, "answer": {...}, "actions": [...], "size": [W,H]}`. Akcie používajú normalizované súradnice 0–1000 (ako CaptchaKraken pointer model): `click` (`points`), `drag` (`drags`), `slide` (`handle`/`from`/`to`), `hold`, `type` (`text`), `refresh`.

Ďalšie endpointy: `GET /api/bootstrap`, `GET /api/health`, `GET /api/models`, `GET /api/models/status`, `POST /api/models/download`. Server binduje iba `127.0.0.1` (porty 8790–8794), akceptuje CORS iba z `chrome-extension://`, `moz-extension://` a loopback originov, limit tela 12 MB, žiadne logovanie obsahu výzvy/odpovede.

## Vývoj a testy

```bash
python3 -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt
python -m unittest discover -s tests -v
python -m captchadecoder.cli smoke-test
python -m captchadecoder.cli models
python -m captchadecoder.cli download --wait
python -m captchadecoder.cli solve captcha.png --json
python -m captchadecoder.desktop_launcher
```

Android:
```bash
cd android
./gradlew-local :app:testDebugUnitTest :app:assembleRelease
```
Lokálne podpisovanie: `android/keystore.properties` (gitignored) alebo env premenné `CAPTCHA_DECODER_KEYSTORE`, `CAPTCHA_DECODER_KEYSTORE_PASSWORD`, `CAPTCHA_DECODER_KEY_ALIAS`, `CAPTCHA_DECODER_KEY_PASSWORD`.

Desktop binárky a balíky: `python scripts/build_desktop_packages.py` (Linux tar.gz, macOS zip, Windows zip, Chrome zip, Firefox xpi, universal zip).

## Známé hranice

- CaptchaKraken je špičkový lokálny model, ale nie je 100 % univerzálny: neznáma otázka, nepokrytý variant alebo neistá odpoveď končí manuálne; model nikdy nevyrába CAPTCHA token — token vydáva skutočný widget po interakcii.
- Desktop `pointer_states` pre Linux x86_64 je oficiálny binárny release; pre Windows/macOS sa buildí z `native/pointer_states` (CPU-only) v CI alebo lokálne (CMake + C++17).
- Android teraz používa rovnaký najlepší model Midnight V2 4B Q4 ako desktop (llama.cpp pointer_states + Kotlin pointer heads); textové CAPTCHA (action "type") spracúva rýchly PP-OCRv6 ONNX model, keďže LM head matica by na telefóne zbytočne zabrala ~2,5 GB RAM. Na zariadeniach s menším množstvom voľnej RAM odporúčame zavrieť aplikácie na pozadí (model potrebuje ~4 GB).
- CaptchaKraken kód a váhy sú LGPL-3.0-only; aplikácia ich distribuuje ako samostatné závislosti/sťahované dáta, nie ako súčasť vlastného zdrojového kódu. Používajte iba na stránkach, kde je automatizácia povolená.
