import argparse
import json
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

from live import build_live, validate_origin


class LivePackageTests(unittest.TestCase):
    def test_origin(self):
        self.assertEqual(validate_origin("https://example.test/"), "https://example.test")
        self.assertEqual(validate_origin("http://192.168.1.10:8765", True),
                         "http://192.168.1.10:8765")
        for origin in ("http://192.168.1.10", "https://example.test/path",
                       "https://user:pass@example.test", "https://example.test?token=x"):
            with self.assertRaises(ValueError):
                validate_origin(origin)
        with self.assertRaises(argparse.ArgumentTypeError):
            validate_origin("http://8.8.8.8", True)

    def test_live_package(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "receiver.zip"
            _, label = build_live("https://example.test", path)
            with ZipFile(path) as archive:
                config = json.loads(archive.read("config.json"))
                self.assertEqual(config["url"], "https://example.test/v1/display/frame")
                self.assertRegex(config["token"], r"^tv_[0-9a-f]{32}$")
                self.assertEqual(config["label"], label)
                self.assertIsNone(archive.testzip())
            build_live("https://example.test", path)
            with ZipFile(path) as archive:
                self.assertNotEqual(json.loads(archive.read("config.json"))["token"], config["token"])


if __name__ == "__main__":
    unittest.main()
