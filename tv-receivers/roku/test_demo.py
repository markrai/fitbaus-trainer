import argparse
import json
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from demo import CUES, FILES, build, lan_address, port_number, snapshot


class RokuDemoTests(unittest.TestCase):
    def test_package(self):
        with tempfile.TemporaryDirectory() as directory:
            path = build("192.168.1.10", 8765, Path(directory) / "app.zip")
            with ZipFile(path) as archive:
                self.assertEqual(set(archive.namelist()), set(FILES) | {"config.json"})
                self.assertEqual(json.loads(archive.read("config.json")),
                                 {"url": "http://192.168.1.10:8765/frame"})
                self.assertIsNone(archive.testzip())

    def test_demo_pause_seek_and_cycle(self):
        self.assertEqual(snapshot(0)["narration"], CUES[0])
        self.assertEqual(snapshot(6)["narration"], CUES[1])
        self.assertEqual(snapshot(24)["clock"], snapshot(31)["clock"])
        self.assertEqual(snapshot(24)["narration"], CUES[3])
        self.assertEqual(snapshot(32)["progress"], 0)
        self.assertEqual(snapshot(48), snapshot(0))
        for tick in range(96):
            self.assertTrue(0 <= snapshot(tick)["progress"] <= 1000)

    def test_address_and_port(self):
        self.assertEqual(lan_address("192.168.1.10"), "192.168.1.10")
        self.assertEqual(port_number("8765"), 8765)
        for host in ("127.0.0.1", "8.8.8.8", "localhost", "0.0.0.0"):
            with self.assertRaises(argparse.ArgumentTypeError):
                lan_address(host)


if __name__ == "__main__":
    unittest.main()
