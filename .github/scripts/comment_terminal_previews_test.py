"""Tests of what comment_terminal_previews.py accepts and writes. Needs no network."""

import os
import tempfile
import unittest
from pathlib import Path

os.environ["GITHUB_REPOSITORY"] = "owner/repo"
os.environ["HEAD_SHA"] = "0123456789abcdef"

import comment_terminal_previews as previews  # noqa: E402

PNG = previews.PNG_SIGNATURE + b"data"


class CommentTerminalPreviewsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.dir = Path(temp.name)

    def assert_rejected(self):
        with self.assertRaises(SystemExit):
            previews.read_images(self.dir)

    def test_readImages_pngFile_returnsItByDemo(self):
        (self.dir / "text-demo.png").write_bytes(PNG)
        self.assertEqual(previews.read_images(self.dir), {"text-demo": PNG})

    def test_readImages_missingDirectory_returnsNothing(self):
        self.assertEqual(previews.read_images(self.dir / "before"), {})

    def test_readImages_nameWithMarkup_isRejected(self):
        (self.dir / "a|<b>.png").write_bytes(PNG)
        self.assert_rejected()

    def test_readImages_notAPng_isRejected(self):
        (self.dir / "a.png").write_bytes(b"<svg>")
        self.assert_rejected()

    def test_readImages_link_isRejected(self):
        (self.dir / "a.png").symlink_to("/etc/passwd")
        self.assert_rejected()

    def test_readImages_tooLarge_isRejected(self):
        (self.dir / "a.png").write_bytes(PNG + bytes(previews.MAX_IMAGE_BYTES))
        self.assert_rejected()

    def test_commentBody_newAndRemovedDemos_showsOneImageEach(self):
        body = previews.comment_body({"old": PNG}, {"fresh": PNG}, ["fresh", "old"], "c0")
        self.assertIn("2 demos look different", body)
        self.assertIn("| *new* | <a href=", body)
        self.assertIn("| *removed* |", body)
        self.assertIn("owner/repo/c0/before/old.png", body)

    def test_commentBody_noDemos_saysSo(self):
        self.assertIn("No demo looks different", previews.comment_body({}, {}, [], None))


if __name__ == "__main__":
    unittest.main()
