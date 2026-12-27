import sys
import tempfile
import types
import unittest
from pathlib import Path
from unittest import mock

from captchadecoder.engine import EngineNotReady, KrakenPointerEngine


class FakeService:
    def __init__(self, folder, binary, quant, gpu, threads, processor):
        self.args = dict(folder=folder, binary=binary, quant=quant, gpu=gpu, threads=threads, processor=processor)
        self.closed = False

    def solve(self, image=None, avoid=None, top=3):
        return {
            "answer": {"action": "click", "points": [[500, 500]], "checks": {}},
            "answers": [
                {"action": "click", "points": [[500, 500]], "checks": {}},
                {"action": "drag", "drags": [{"from": [1, 1], "to": [9, 9]}], "checks": {}},
            ],
            "size": [image.width, image.height],
        }

    def close(self):
        self.closed = True


class FakeManager:
    def __init__(self, installed=True, root=Path("/tmp/model")):
        self.installed = installed
        self.root = root

    def is_installed(self, model_id):
        return self.installed

    def model_dir(self, model_id):
        return self.root


class EngineTest(unittest.TestCase):
    def test_not_installed_raises_not_ready_without_touching_network(self):
        engine = KrakenPointerEngine("captchakraken-twilight-v2-q4", FakeManager(installed=False))
        with self.assertRaises(EngineNotReady) as ctx:
            engine.solve(b"not-an-image")
        self.assertIn("not downloaded", str(ctx.exception))

    def test_normalizes_captchakraken_result(self):
        calls = {}

        class Wrapped(FakeService):
            def __init__(self, *a, **k):
                calls["init"] = (a, k)
                super().__init__(*a, **k)

        module = types.ModuleType("captchakraken.pointer.llamacpp_engine")
        module.LlamaCppPointerService = Wrapped
        fake_pkg = types.ModuleType("captchakraken")
        fake_pointer = types.ModuleType("captchakraken.pointer")
        fake_pointer.llamacpp_engine = module
        with tempfile.TemporaryDirectory() as td:
            binary = Path(td) / "pointer_states"
            binary.write_bytes(b"x")
            with mock.patch.dict(sys.modules, {
                "captchakraken": fake_pkg,
                "captchakraken.pointer": fake_pointer,
                "captchakraken.pointer.llamacpp_engine": module,
            }):
                engine = KrakenPointerEngine(
                    "captchakraken-twilight-v2-q4",
                    FakeManager(root=Path(td)),
                    binary_path=binary,
                    threads=2,
                    gpu=False,
                )
                from io import BytesIO
                from PIL import Image
                buf = BytesIO()
                Image.new("RGB", (64, 32), (255, 255, 255)).save(buf, format="PNG")
                result = engine.solve(buf.getvalue())
                self.assertTrue(result["ok"])
                self.assertEqual(result["model"], "captchakraken-twilight-v2-q4")
                self.assertEqual(result["engine"], "captchakraken-llamacpp")
                self.assertEqual(result["size"], [64, 32])
                self.assertEqual(result["answer"]["action"], "click")
                self.assertEqual(len(result["actions"]), 2)
                engine.close()
        self.assertTrue(calls["init"][1]["gpu"] is False)
        self.assertEqual(calls["init"][1]["quant"], "Q4_K_M")


if __name__ == "__main__":
    unittest.main()
