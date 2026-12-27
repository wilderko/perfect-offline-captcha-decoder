import tarfile
import tempfile
import unittest
import zipfile
from pathlib import Path

from scripts import build_desktop_packages as builder


class PackagingTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_dist = builder.DIST
        builder.DIST = Path(self.tmp.name)

    def tearDown(self):
        builder.DIST = self.old_dist
        self.tmp.cleanup()

    def test_builds_all_desktop_archives(self):
        linux = builder.build_linux()
        macos = builder.build_macos()
        windows = builder.build_windows()
        for p in (linux, macos, windows):
            self.assertTrue(p.is_file())
            self.assertGreater(p.stat().st_size, 1000)
        with tarfile.open(linux, "r:gz") as tf:
            names = tf.getnames()
        self.assertTrue(any(n.endswith("captchadecoder/cli.py") for n in names))
        self.assertTrue(any(n.endswith("run_desktop.py") for n in names))
        self.assertTrue(any("browser-extension/manifest.json" in n for n in names))
        with zipfile.ZipFile(windows) as zf:
            self.assertTrue(any(n.endswith("windows/install-windows.ps1") for n in zf.namelist()))
        with zipfile.ZipFile(macos) as zf:
            self.assertTrue(any(n.endswith("macos/install-macos.sh") for n in zf.namelist()))


if __name__ == "__main__":
    unittest.main()
