import base64
import json
import threading
import unittest
import urllib.error
import urllib.request

from captchadecoder.engine import FakeEngine
from captchadecoder.server import ApiServer, DecoderService, decode_image_payload, is_allowed_origin

TINY_PNG = base64.b64encode(
    b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01"
    b"\x08\x06\x00\x00\x00\x1f\x15\xc4\x89\x00\x00\x00\rIDATx\x9cc\xf8\xcf\xc0"
    b"\x00\x00\x03\x01\x01\x00\x18\xdd\x8d\xb0\x00\x00\x00\x00IEND\xaeB`\x82"
).decode()


class ServerTest(unittest.TestCase):
    def setUp(self):
        self.service = DecoderService(engine_factory=lambda _m: FakeEngine(), settings={"model": "fake"})
        self.server = ApiServer(self.service, port=0)
        self.server.start()
        self.base = self.server.base_url

    def tearDown(self):
        self.server.close()
        self.service.close()

    def request(self, path, method="GET", body=None, headers=None):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(self.base + path, data=data, method=method,
                                     headers={"Content-Type": "application/json", **(headers or {})})
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status, dict(resp.headers), json.loads(resp.read().decode())

    def test_bootstrap_identifies_app_and_loopback(self):
        status, headers, data = self.request("/api/bootstrap")
        self.assertEqual(status, 200)
        self.assertEqual(data["app_id"], "captchadecoder")
        self.assertEqual(data["version"], "1.2.0")
        self.assertGreater(data["port"], 0)

    def test_solve_returns_actions_with_fake_engine(self):
        status, _, data = self.request("/api/solve", "POST", {"image": TINY_PNG})
        self.assertEqual(status, 200)
        self.assertTrue(data["ok"])
        self.assertEqual(data["answer"]["action"], "type")
        self.assertEqual(data["answer"]["text"], "ABCD")
        self.assertEqual(data["size"], [320, 120])

    def test_invalid_base64_returns_400(self):
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            self.request("/api/solve", "POST", {"image": "!!!not base64!!!"})
        self.assertEqual(ctx.exception.code, 400)

    def test_missing_image_returns_400(self):
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            self.request("/api/solve", "POST", {})
        self.assertEqual(ctx.exception.code, 400)

    def test_unknown_model_download_returns_404(self):
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            self.request("/api/models/download", "POST", {"id": "does-not-exist"})
        self.assertEqual(ctx.exception.code, 404)

    def test_website_origin_is_rejected_for_cors(self):
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            self.request("/api/health", headers={"Origin": "https://evil.example"})
        self.assertEqual(ctx.exception.code, 403)

    def test_extension_origin_is_allowed(self):
        status, headers, _ = self.request("/api/health", headers={"Origin": "chrome-extension://abcdef"})
        self.assertEqual(status, 200)
        self.assertEqual(headers.get("Access-Control-Allow-Origin"), "chrome-extension://abcdef")

    def test_model_not_ready_returns_503(self):
        def factory(_m):
            from captchadecoder.engine import EngineNotReady
            class NotReady:
                def solve(self, *a, **k):
                    raise EngineNotReady("model missing")
                def close(self):
                    pass
            return NotReady()
        service = DecoderService(engine_factory=factory, settings={"model": "captchakraken-midnight-v2-q4"})
        server = ApiServer(service, port=0)
        server.start()
        try:
            req = urllib.request.Request(server.base_url + "/api/solve",
                                         data=json.dumps({"image": TINY_PNG}).encode(),
                                         headers={"Content-Type": "application/json"}, method="POST")
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(req, timeout=5)
            self.assertEqual(ctx.exception.code, 503)
            body = json.loads(ctx.exception.read().decode())
            self.assertTrue(body["model_not_ready"])
        finally:
            server.close()
            service.close()

    def test_origin_validation_pure(self):
        self.assertTrue(is_allowed_origin(None))
        self.assertTrue(is_allowed_origin("moz-extension://abc"))
        self.assertTrue(is_allowed_origin("http://127.0.0.1:8790"))
        self.assertFalse(is_allowed_origin("https://example.com"))
        self.assertFalse(is_allowed_origin("http://127.0.0.1.evil.com"))

    def test_humanize_endpoint_returns_trained_trajectory(self):
        status, _, data = self.request("/api/humanize", "POST", {"from": [100, 120], "to": [420, 260]})
        self.assertEqual(status, 200)
        self.assertTrue(data["ok"])
        self.assertEqual(data["engine"], "captchakraken-myuri")
        pts = data["points"]
        self.assertGreaterEqual(len(pts), 2)
        self.assertLess(abs(pts[0][0] - 100), 2.0)
        self.assertLess(abs(pts[0][1] - 120), 2.0)
        self.assertLess(abs(pts[-1][0] - 420), 2.0)
        self.assertLess(abs(pts[-1][1] - 260), 2.0)
        timings = [p[2] for p in pts]
        self.assertEqual(timings, sorted(timings))
        # dense enough for realistic 125 Hz pointer reporting
        if len(pts) > 2:
            gaps = [timings[i] - timings[i - 1] for i in range(1, len(timings))]
            self.assertLessEqual(max(gaps), 8.1)

    def test_humanize_rejects_invalid_points(self):
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            self.request("/api/humanize", "POST", {"from": [1], "to": [2, 3]})
        self.assertEqual(ctx.exception.code, 400)

    def test_decode_image_payload_accepts_data_url(self):
        raw = decode_image_payload({"image": "data:image/png;base64," + TINY_PNG})
        self.assertTrue(raw.startswith(b"\x89PNG"))


if __name__ == "__main__":
    unittest.main()
