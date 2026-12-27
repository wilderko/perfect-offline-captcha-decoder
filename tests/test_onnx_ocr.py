import unittest

from captchadecoder.onnx_ocr import ctc_decode


class CtcTest(unittest.TestCase):
    def test_blank_and_repeat_collapse(self):
        classes = 5
        charset = ["blank", "A", "B", "C", "D"]
        ids = [0, 1, 1, 0, 2, 2, 0, 3]
        logits = [[10.0 if c == ids[t] else 0.0 for c in range(classes)] for t in range(len(ids))]
        text, conf = ctc_decode(logits, charset)
        self.assertEqual(text, "ABC")
        self.assertGreater(conf, 0.9)

    def test_empty(self):
        text, conf = ctc_decode([], ["blank", "A"])
        self.assertEqual(text, "")
        self.assertEqual(conf, 0.0)

    def test_accepts_numpy_logits(self):
        import numpy as np
        logits = np.zeros((2, 3), dtype=np.float32)
        logits[0, 1] = 5.0
        logits[1, 2] = 5.0
        text, _ = ctc_decode(logits, ["blank", "A", "B"])
        self.assertEqual(text, "AB")

    def test_out_of_range_class_is_ignored(self):
        logits = [[0.0, 0.0], [0.0, 9.0]]
        text, _ = ctc_decode(logits, ["blank", "A"])
        self.assertEqual(text, "A")


if __name__ == "__main__":
    unittest.main()
