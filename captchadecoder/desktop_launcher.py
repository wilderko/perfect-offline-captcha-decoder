"""Desktop GUI (Tkinter) with the local HTTP API server."""

from __future__ import annotations

import argparse
import base64
import json
import os
import sys
import threading
from pathlib import Path
from typing import Optional

from . import APP_NAME, __version__
from .cli import maybe_auto_download
from .config import DEFAULT_PORT, data_dir, load_settings
from .downloads import ModelManager
from .server import ApiServer, DecoderService, pick_free_port


def _run_gui() -> int:
    import tkinter as tk
    from tkinter import filedialog, messagebox, ttk

    settings = load_settings()
    service = DecoderService(manager=ModelManager(), settings=settings)
    start_port = int(settings.get("port") or DEFAULT_PORT)
    try:
        port = pick_free_port(start_port)
    except OSError:
        port = pick_free_port(DEFAULT_PORT)
    server = ApiServer(service, port=port)
    server.start()
    maybe_auto_download(service)

    root = tk.Tk()
    root.title(f"{APP_NAME} {__version__}")
    root.geometry("680x560")
    root.minsize(560, 460)

    bg = "#0b0f14"
    fg = "#e6edf3"
    accent = "#22c55e"
    root.configure(bg=bg)

    style = ttk.Style(root)
    try:
        style.theme_use("clam")
    except tk.TclError:
        pass
    style.configure("TFrame", background=bg)
    style.configure("TLabel", background=bg, foreground=fg, font=("DejaVu Sans", 10))
    style.configure("Title.TLabel", font=("DejaVu Sans", 18, "bold"))
    style.configure("Muted.TLabel", foreground="#8b949e")
    style.configure("TButton", padding=6)
    style.configure("Accent.TButton", background=accent, foreground="#03110a")
    style.configure("Horizontal.TProgressbar", background=accent)

    frame = ttk.Frame(root, padding=18)
    frame.pack(fill="both", expand=True)

    ttk.Label(frame, text="Perfect Offline Captcha Decoder", style="Title.TLabel").pack(anchor="w")
    ttk.Label(frame, text="100% offline · local model · zero cloud traffic", style="Muted.TLabel").pack(anchor="w", pady=(2, 12))

    status_var = tk.StringVar(value=f"Local API: {server.base_url}")
    ttk.Label(frame, textvariable=status_var).pack(anchor="w")

    model_var = tk.StringVar(value="Model status: checking…")
    ttk.Label(frame, textvariable=model_var).pack(anchor="w", pady=(8, 2))
    progress = ttk.Progressbar(frame, maximum=100, mode="determinate")
    progress.pack(fill="x", pady=(0, 10))

    result_var = tk.StringVar(value="No result yet. Choose a CAPTCHA image or use the browser extension.")
    result_label = ttk.Label(frame, textvariable=result_var, wraplength=620, justify="left")
    result_label.pack(anchor="w", pady=(0, 10))

    buttons = ttk.Frame(frame)
    buttons.pack(fill="x", pady=(0, 10))

    state = {"image": None, "busy": False, "download_started": False}

    def refresh_model():
        st = service.manager.state(service.model_id)
        installed = service.manager.is_installed(service.model_id)
        if st.status == "downloading" or st.status == "verifying":
            model_var.set(f"Downloading {service.model_id}: {st.percent:.1f}% ({st.file})")
            progress["value"] = st.percent
        elif st.status == "error":
            model_var.set(f"Model download error: {st.error}")
        elif installed:
            model_var.set(f"Model ready: {service.model_id} ({service.manager.model_dir(service.model_id)})")
            progress["value"] = 100
        else:
            model_var.set(f"Model not downloaded: {service.model_id} ({service.manager.state(service.model_id).as_dict()['status']})")
            progress["value"] = 0
        root.after(500, refresh_model)

    def download_clicked():
        if state["download_started"]:
            return
        state["download_started"] = True
        try:
            service.start_download(service.model_id)
            status_var.set(f"Downloading model in background… local API {server.base_url}")
        except Exception as exc:  # noqa: BLE001
            state["download_started"] = False
            messagebox.showerror(APP_NAME, str(exc))

    def solve_bytes(data: bytes):
        if state["busy"]:
            return
        state["busy"] = True
        result_var.set("Solving locally…")
        status_var.set("Solving…")

        def work():
            try:
                res = service.solve({"image": base64.b64encode(data).decode("ascii")})
                ans = res.get("answer") or {}
                if ans.get("action") == "type":
                    text = ans.get("text", "")
                    summary = f"Answer: {text}"
                else:
                    summary = "Actions: " + json.dumps(res.get("actions") or [ans], ensure_ascii=False)
                root.after(0, lambda: _done(summary))
            except Exception as exc:  # noqa: BLE001
                root.after(0, lambda e=exc: _failed(str(e)))

        threading.Thread(target=work, daemon=True).start()

    def _done(summary: str):
        state["busy"] = False
        result_var.set(summary)
        status_var.set(f"Local API: {server.base_url}")
        try:
            root.clipboard_clear()
            root.clipboard_append(summary.split(": ", 1)[-1])
        except tk.TclError:
            pass

    def _failed(message: str):
        state["busy"] = False
        result_var.set(f"Error: {message}")
        status_var.set(f"Local API: {server.base_url}")

    def choose_image():
        path = filedialog.askopenfilename(
            title="Choose a CAPTCHA image",
            filetypes=[("Images", "*.png *.jpg *.jpeg *.webp *.bmp *.gif"), ("All files", "*.*")],
        )
        if not path:
            return
        try:
            data = Path(path).read_bytes()
        except OSError as exc:
            messagebox.showerror(APP_NAME, str(exc))
            return
        state["image"] = data
        solve_bytes(data)

    def paste_image():
        try:
            from PIL import ImageGrab
            import io

            img = ImageGrab.grabclipboard()
            if img is None:
                messagebox.showinfo(APP_NAME, "Clipboard does not contain an image.")
                return
            if isinstance(img, list) and img:
                img = __import__("PIL.Image").Image.open(img[0])
            buf = io.BytesIO()
            img.save(buf, format="PNG")
            state["image"] = buf.getvalue()
            solve_bytes(state["image"])
        except Exception as exc:  # noqa: BLE001
            messagebox.showerror(APP_NAME, f"Clipboard image failed: {exc}")

    def open_data_folder():
        path = data_dir()
        path.mkdir(parents=True, exist_ok=True)
        try:
            if sys.platform == "win32":
                os.startfile(path)  # type: ignore[attr-defined]
            elif sys.platform == "darwin":
                os.system(f'open "{path}"')
            else:
                os.system(f'xdg-open "{path}"')
        except Exception:  # noqa: BLE001
            pass

    ttk.Button(buttons, text="📷 Choose image", command=choose_image).pack(side="left", padx=(0, 8))
    ttk.Button(buttons, text="📋 Paste image", command=paste_image).pack(side="left", padx=(0, 8))
    ttk.Button(buttons, text="⬇ Download model", command=download_clicked).pack(side="left", padx=(0, 8))
    ttk.Button(buttons, text="📁 Data", command=open_data_folder).pack(side="left")

    info = (
        "Browser extensions connect automatically to this local server. "
        "The server accepts requests only from extension origins and never sends images anywhere."
    )
    ttk.Label(frame, text=info, style="Muted.TLabel", wraplength=620, justify="left").pack(anchor="w", pady=(14, 0))

    refresh_model()

    def on_close():
        try:
            server.close()
            service.close()
        finally:
            root.destroy()

    root.protocol("WM_DELETE_WINDOW", on_close)
    root.mainloop()
    return 0


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(prog="captcha-decoder-app")
    parser.add_argument("--smoke-test", action="store_true")
    parser.add_argument("--version", action="version", version=f"{APP_NAME} {__version__}")
    parser.add_argument("--no-gui", action="store_true")
    args = parser.parse_args(argv)
    if args.smoke_test:
        from .cli import cmd_smoke_test
        return cmd_smoke_test(args)
    if args.no_gui or not os.environ.get("DISPLAY") and sys.platform.startswith("linux"):
        from .cli import main as cli_main
        return cli_main(["serve", "--no-auto-download"] if args.no_gui else ["serve"])
    return _run_gui()


if __name__ == "__main__":
    raise SystemExit(main())
