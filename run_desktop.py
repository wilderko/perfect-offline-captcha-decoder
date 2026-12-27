"""PyInstaller-safe desktop entrypoint."""

from captchadecoder.desktop_launcher import main

if __name__ == "__main__":
    raise SystemExit(main())
