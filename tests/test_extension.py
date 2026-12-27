import json
import re
import shutil
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path

from scripts import build_desktop_packages as builder

ROOT = Path(__file__).resolve().parent.parent
EXT = ROOT / "browser-extension"


class ExtensionTest(unittest.TestCase):
    def test_manifest_is_mv3_and_cross_browser(self):
        m = json.loads((EXT / "manifest.json").read_text())
        self.assertEqual(m["manifest_version"], 3)
        self.assertIn("service_worker", m["background"])
        self.assertIn("scripts", m["background"])
        self.assertTrue(m["browser_specific_settings"]["gecko"]["id"].endswith("@offlinecaptchadecoder.app"))
        self.assertEqual(m["browser_specific_settings"]["gecko"]["data_collection_permissions"]["required"], ["none"])
        self.assertTrue(m["content_scripts"][0]["all_frames"])
        self.assertIn("<all_urls>", m["host_permissions"])
        self.assertTrue(any(h.startswith("http://127.0.0.1") for h in m["host_permissions"]))

    def test_popup_and_content_scripts_referenced_exist(self):
        m = json.loads((EXT / "manifest.json").read_text())
        for p in [m["action"]["default_popup"], m["background"]["service_worker"], *m["content_scripts"][0]["js"]]:
            self.assertTrue((EXT / p).is_file(), p)
        for p in m["icons"].values():
            self.assertTrue((EXT / p).is_file(), p)

    def test_no_cloud_endpoints_in_extension_code(self):
        for path in [EXT / "background.js", EXT / "content.js", EXT / "popup.js"]:
            text = path.read_text()
            urls = re.findall(r"https?://[^\s\"'`)]+", text)
            for url in urls:
                self.assertTrue(url.startswith(("http://127.0.0.1", "http://localhost")), f"{path.name}: {url}")

    def test_javascript_syntax_when_node_available(self):
        node = shutil.which("node")
        if not node:
            self.skipTest("node not installed")
        for name in ["background.js", "content.js", "popup.js"]:
            res = subprocess.run([node, "--check", str(EXT / name)], capture_output=True, text=True)
            self.assertEqual(res.returncode, 0, res.stderr)

    def test_extension_zips_differ_for_chrome_and_firefox(self):
        with tempfile.TemporaryDirectory() as td:
            old_dist = builder.DIST
            builder.DIST = Path(td)
            try:
                chrome = builder.build_chrome_extension()
                firefox = builder.build_firefox_extension()
            finally:
                builder.DIST = old_dist
            with zipfile.ZipFile(chrome) as zf:
                m = json.loads(zf.read("manifest.json"))
                self.assertNotIn("browser_specific_settings", m)
                self.assertNotIn("scripts", m["background"])
                self.assertIn("service_worker", m["background"])
                names = set(zf.namelist())
                self.assertIn("content.js", names)
                self.assertIn("background.js", names)
            with zipfile.ZipFile(firefox) as zf:
                m = json.loads(zf.read("manifest.json"))
                self.assertIn("browser_specific_settings", m)
                self.assertNotIn("service_worker", m["background"])
                self.assertIn("scripts", m["background"])

    def test_content_script_handles_frames_and_auto_mode(self):
        text = (EXT / "content.js").read_text()
        self.assertIn("CDC_APPLY_ACTIONS", text)
        self.assertIn("CDC_CAPTURE_VISIBLE", text)
        self.assertIn("CDC_SOLVE", text)
        self.assertIn("autoSolve", text)
        self.assertIn("MutationObserver", text)
        self.assertIn("elementFromPoint", text)
        self.assertIn("CDC_HUMANIZE", text)
        self.assertIn("fallbackTrajectory", text)
        self.assertIn("humanClick", text)
        self.assertIn("humanDrag", text)
        self.assertIn("clickSubmitButton", text)
        self.assertIn("CDC_ACTIONS_DONE", text)
        bg = (EXT / "background.js").read_text()
        self.assertIn("CDC_HUMANIZE", bg)
        self.assertIn("/api/humanize", bg)
        self.assertIn("humanize", bg)
        self.assertIn("autoSubmit", bg)


if __name__ == "__main__":
    unittest.main()
