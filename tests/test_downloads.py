import hashlib
import http.server
import os
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

from captchadecoder.downloads import (
    DownloadError,
    DownloadState,
    ModelManager,
    _fetch_into,
    sha256_file,
)
from captchadecoder.model_registry import ModelFile, ModelSpec


class RangeHandler(http.server.BaseHTTPRequestHandler):
    payload = b""
    requests = 0

    def log_message(self, *args):
        return

    def do_GET(self):
        type(self).requests += 1
        data = type(self).payload
        rng = self.headers.get("Range")
        if rng and rng.startswith("bytes="):
            start = int(rng.split("=")[1].split("-")[0])
            body = data[start:]
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{len(data)-1}/{len(data)}")
        else:
            body = data
            self.send_response(200)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class DownloadsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        RangeHandler.payload = b"hello captcha model bytes " * 1000
        RangeHandler.requests = 0
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), RangeHandler)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.tmp.cleanup()

    def test_resumable_download_verifies_sha_and_reuses_part(self):
        data = RangeHandler.payload
        sha = hashlib.sha256(data).hexdigest()
        dest = self.root / "model.bin"
        part = dest.with_name(dest.name + ".part")
        part.write_bytes(data[:17])
        seen = []
        _fetch_into(f"http://127.0.0.1:{self.port}/model", dest, len(data), sha, seen.append, threading.Event())
        self.assertEqual(dest.read_bytes(), data)
        self.assertFalse(part.exists())
        self.assertEqual(sum(seen), len(data) - 17)
        self.assertGreaterEqual(RangeHandler.requests, 1)

    def test_sha_mismatch_is_rejected_and_part_removed(self):
        dest = self.root / "bad.bin"
        with self.assertRaises(DownloadError):
            _fetch_into(f"http://127.0.0.1:{self.port}/model", dest, len(RangeHandler.payload),
                        "0" * 64, lambda n: None, threading.Event())
        self.assertFalse(dest.exists())
        self.assertFalse(dest.with_name(dest.name + ".part").exists())

    def test_model_manager_installs_and_marks_verified(self):
        payload = b"tiny model"
        sha = hashlib.sha256(payload).hexdigest()
        spec = ModelSpec(
            id="test-model", title="Test", description="", family="captchakraken",
            license_code="MIT", license_weights="MIT", license_url="https://example/license",
            source_url="https://example/source", quant="Q4", pc_min_ram_gb=1,
            files=(ModelFile("gguf", "repo", "x.gguf", sha, len(payload), "x.gguf"),),
        )

        def fetcher(url, dest, size, expected_sha, on_bytes, cancel):
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(payload)
            on_bytes(len(payload))

        with mock.patch("captchadecoder.downloads.get_model", return_value=spec):
            manager = ModelManager(root=self.root, fetcher=fetcher)
            self.assertFalse(manager.is_installed("test-model"))
            self.assertTrue(manager.start_download("test-model"))
            state = manager.wait("test-model", timeout=5)
            self.assertEqual(state.status, "ready", state.error)
            self.assertTrue(manager.is_installed("test-model"))
            self.assertTrue((self.root / "test-model" / ".verified.json").is_file())

    def test_model_manager_reports_verification_error(self):
        spec = ModelSpec(
            id="bad-model", title="Bad", description="", family="captchakraken",
            license_code="MIT", license_weights="MIT", license_url="https://example/license",
            source_url="https://example/source", quant="Q4", pc_min_ram_gb=1,
            files=(ModelFile("gguf", "repo", "x.gguf", "a" * 64, 4, "x.gguf"),),
        )

        def bad_fetcher(url, dest, size, expected_sha, on_bytes, cancel):
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(b"nope")
            on_bytes(4)

        with mock.patch("captchadecoder.downloads.get_model", return_value=spec):
            manager = ModelManager(root=self.root, fetcher=bad_fetcher)
            manager.start_download("bad-model")
            state = manager.wait("bad-model", timeout=5)
            self.assertEqual(state.status, "error")
            self.assertIn("verification", state.error.lower())

    def test_state_percent(self):
        st = DownloadState("m", status="downloading", downloaded=50, total=200)
        self.assertEqual(st.as_dict()["percent"], 25.0)


if __name__ == "__main__":
    unittest.main()
