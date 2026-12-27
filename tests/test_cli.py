import io
import json
import unittest
from contextlib import redirect_stdout

from captchadecoder import cli


class CliTest(unittest.TestCase):
    def test_smoke_test_passes(self):
        buf = io.StringIO()
        with redirect_stdout(buf):
            rc = cli.main(["smoke-test"])
        self.assertEqual(rc, 0)
        self.assertIn("smoke-test ok", buf.getvalue())

    def test_models_lists_captchakraken_models(self):
        buf = io.StringIO()
        with redirect_stdout(buf):
            rc = cli.main(["models"])
        self.assertEqual(rc, 0)
        self.assertIn("captchakraken-midnight-v2-q4", buf.getvalue())
        self.assertIn("captchakraken-twilight-v2-q4", buf.getvalue())


if __name__ == "__main__":
    unittest.main()
