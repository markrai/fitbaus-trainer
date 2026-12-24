import argparse
import json
import tempfile
import struct
import unittest
from pathlib import Path
from zipfile import ZipFile
from xml.etree import ElementTree

from demo import build
from live import build_live, existing_config, generate, validate_origin


class LivePackageTests(unittest.TestCase):
    def test_channel_icons_in_both_packages(self):
        with tempfile.TemporaryDirectory() as directory:
            for mode in ("demo", "live"):
                path = Path(directory) / (mode + ".zip")
                if mode == "demo":
                    build("192.168.1.10", 8765, path)
                else:
                    build_live("https://example.test", path)
                with ZipFile(path) as archive:
                    manifest = dict(line.split("=", 1) for line in
                                    archive.read("manifest").decode("utf-8").splitlines()
                                    if "=" in line)
                    for resolution, size in (("hd", (290, 218)), ("fhd", (540, 405))):
                        name = "images/channel-icon-" + resolution + ".png"
                        self.assertEqual(manifest["mm_icon_focus_" + resolution], "pkg:/" + name)
                        data = archive.read(name)
                        self.assertEqual(data[:8], b"\x89PNG\r\n\x1a\n")
                        self.assertEqual(data[12:16], b"IHDR")
                        self.assertEqual(struct.unpack(">II", data[16:24]), size)
                    self.assertIsNone(archive.testzip())

    def test_remote_seek_uses_native_position_and_preserves_session(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "receiver.zip"
            build_live("https://example.test", path)
            with ZipFile(path) as archive:
                audio = archive.read("components/RemoteAudio.brs").decode("utf-8")
            apply = audio.split("sub applyRemoteAudio(frame as Object)", 1)[1].split("end sub", 1)[0]
            native = apply.split('else if sameTrack and not sameSeek', 1)[1].split('else if sameSeek', 1)[0]
            self.assertIn('command.mode = "playing"', native)
            self.assertIn('m.remoteTarget = command.position_ms', native)
            self.assertIn('m.remoteAudio.seek = m.remoteTarget / 1000.0', native)
            self.assertIn('publishRemoteReport("loading")', native)
            self.assertNotIn('m.remoteAudio.control = "stop"', native)
            self.assertNotIn('mute = false', native)
            self.assertIn('if m.remotePosition > 0 then content.PlayStart', audio)
            tick = audio.split("sub onRemoteAudioTick()", 1)[1]
            native_wait = tick.split('if stage = "in-place-seeking"', 1)[1].split('if stage = "starting"', 1)[0]
            self.assertIn('if confirmRemoteTarget(state) then return', native_wait)
            self.assertIn('elapsed >= 6000', native_wait)
            self.assertIn('m.remotePosition = m.remoteTarget', native_wait)
            self.assertIn('m.remoteStage = "stopping"', native_wait)
            self.assertNotIn('failRemoteAudio()', native_wait)
            self.assertLess(tick.index('if stage = "starting" or stage = "seeking"'),
                            tick.index('if state = "error" or state = "stopped"'))
            confirm = audio.split("function confirmRemoteTarget", 1)[1].split("end function", 1)[0]
            self.assertIn('if value = invalid then return false', confirm)
            self.assertIn('if value < 0 then return false', confirm)
            self.assertLess(confirm.index('if position < m.remoteTarget'), confirm.index('m.remoteAudio.mute = false'))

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
                reader = ElementTree.fromstring(archive.read("components/FrameReader.xml"))
                report = reader.find(".//field[@id='audioReport']")
                self.assertIsNotNone(report)
                self.assertEqual(report.get("type"), "assocarray")
                command = reader.find(".//field[@id='playbackCommand']")
                self.assertIsNotNone(command)
                self.assertEqual(command.get("type"), "assocarray")
                scene = ElementTree.fromstring(archive.read("components/ReadAlongScene.xml"))
                clock = scene.find(".//Timer[@id='remoteAudioClock']")
                self.assertEqual(clock.get("duration"), "0.25")
                self.assertEqual(clock.get("repeat"), "true")
                scene_script = archive.read("components/ReadAlongScene.brs").decode("utf-8")
                audio_script = archive.read("components/RemoteAudio.brs").decode("utf-8")
                self.assertIn("packet.track = command.track and packet.seek = command.seek", scene_script)
                self.assertIn("position = m.remotePosition", scene_script)
                self.assertIn("if position < cue.start_ms then exit for", scene_script)
                self.assertIn("if position < cue.end_ms", scene_script)
                self.assertIn("renderTimedNarration(state)", audio_script)
                cover = scene.find(".//Poster[@id='bookCover']")
                self.assertEqual(cover.get("translation"), "[72,32]")
                self.assertEqual(cover.get("loadDisplayMode"), "scaleToFit")
                self.assertEqual(cover.get("visible"), "false")
                self.assertEqual(scene.find(".//Label[@id='bookTitle']").get("translation"), "[160,40]")
                self.assertEqual(scene.find(".//Label[@id='author']").get("translation"), "[160,88]")
                viewport = scene.find(".//Group[@id='passageViewport']")
                self.assertEqual(viewport.get("translation"), "[90,155]")
                self.assertEqual(viewport.get("clippingRect"), "[0,0,1100,306]")
                narration = viewport.find("Label[@id='narration']")
                self.assertEqual(narration.get("translation"), "[0,0]")
                self.assertEqual(narration.get("height"), "0")
                self.assertEqual(narration.get("numLines"), "0")
                self.assertEqual(narration.get("maxLines"), "0")
                self.assertEqual(narration.get("wrap"), "true")
                self.assertEqual(narration.get("scaleRotateCenter"), "[0,0]")
                self.assertIsNone(scene.find(".//Label[@id='passageHint']"))
                self.assertEqual(scene.find(".//Label[@id='summary']").get("translation"), "[150,470]")
                percent = scene.find(".//Label[@id='progressPercent']")
                self.assertEqual(percent.get("horizAlign"), "center")
                self.assertEqual(percent.get("height"), "40")
                self.assertEqual(percent.get("color"), "0x000000FF")
                thumb = scene.find(".//Group[@id='progressThumb']")
                self.assertEqual(thumb.get("visible"), "false")
                self.assertEqual(thumb.find("Poster").get("uri"), "pkg:/images/progress-thumb.png")
                self.assertEqual(scene.find(".//Rectangle[@id='progress']").get("height"), "5")
                self.assertEqual(struct.unpack(">II", archive.read("images/progress-thumb.png")[16:24]), (80, 80))
                self.assertIsNotNone(scene.find(".//BookCoverReader[@id='coverReader']"))
                cover_task = archive.read("components/BookCoverReader.brs").decode("utf-8")
                self.assertIn("transfer.AsyncGetToFile(partial)", cover_task)
                self.assertIn("for attempt = 1 to 3", cover_task)
                self.assertIn('transfer.AddHeader("Authorization", "Bearer " + config.token)', cover_task)
                self.assertIn("info.size <= 262144", cover_task)
                self.assertIn("coverRequestCurrent(request)", cover_task)
                self.assertIn("components/BookCoverReader.xml", archive.namelist())
                self.assertIn("title=FitBaus Audiobooks", archive.read("manifest").decode("utf-8").splitlines())
                self.assertIn("m.bookCover.uri = result.uri", scene_script)
                self.assertIn("result.serial <> m.coverSerial", scene_script)
                self.assertIn('if session = m.coverSession then return', scene_script)
                self.assertIn('showProgress(frame.progress, true)', scene_script)
                self.assertIn("m.progressThumb.translation = [52.0 + filled, 642.5]", scene_script)
                self.assertIn('whole.ToStr() + "%"', scene_script)
                self.assertNotIn("progressContrast", scene_script)
                audio = scene.find(".//Audio[@id='remoteAudio']")
                self.assertIsNotNone(audio)
                self.assertEqual(audio.get("mute"), "true")
                lease = scene.find(".//Timer[@id='remoteAudioLease']")
                self.assertEqual(lease.get("duration"), "6")
                self.assertEqual(lease.get("repeat"), "false")
                self.assertIn("components/RemoteAudio.brs", archive.namelist())
                self.assertTrue(any(script.get("uri") == "pkg:/components/RemoteAudio.brs"
                                    for script in scene.findall("script")))
                summary = scene.find(".//Label[@id='summary']")
                self.assertIsNotNone(summary)
                self.assertEqual(summary.get("font"), "font:MediumSystemFont")
                self.assertEqual(summary.get("width"), "980")
                self.assertEqual(summary.get("height"), "0")
                self.assertEqual(summary.get("numLines"), "0")
                self.assertEqual(summary.get("maxLines"), "0")
                self.assertEqual(summary.get("wrap"), "true")
                self.assertEqual(summary.get("scaleRotateCenter"), "[0,0]")
                awake = scene.find(".//Video[@id='keepAwake']")
                self.assertIsNotNone(awake)
                self.assertEqual(awake.get("visible"), "false")
                self.assertEqual(awake.get("disableScreenSaver"), "false")
                self.assertIsNone(awake.get("content"))
                watchdog = scene.find(".//Timer[@id='awakeTimeout']")
                self.assertIsNotNone(watchdog)
                self.assertEqual(watchdog.get("repeat"), "false")
                self.assertEqual(watchdog.get("duration"), "12")
            build_live("https://example.test", path)
            with ZipFile(path) as archive:
                self.assertNotEqual(json.loads(archive.read("config.json"))["token"], config["token"])

    def test_long_passage_receiver_fits_complete_text_without_navigation(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "receiver.zip"
            build_live("https://example.test", path)
            with ZipFile(path) as archive:
                scene = archive.read("components/ReadAlongScene.brs").decode("utf-8")
                reader = archive.read("components/FrameReader.brs").decode("utf-8")
            self.assertIn('transfer.AddHeader("X-Fitbaus-Long-Passages", "v1")', reader)
            self.assertIn("if live then limit = 24000", reader)
            self.assertIn('if key = "narration" and schema = "fitbaus.display/v1" then limit = 1200', reader)
            self.assertIn("Len(cue.text) > 1200", scene)
            self.assertIn("showPassage(text, key)", scene)
            self.assertIn("if key = m.passageKey and text = m.passageText then return", scene)
            self.assertIn("m.narration.text = text", scene)
            self.assertNotIn("passageOffset", scene)
            self.assertNotIn("passageHint", scene)
            keys = scene.split("function onKeyEvent", 1)[1].split("end function", 1)[0]
            self.assertNotIn('key = "left"', keys)
            self.assertNotIn('key = "right"', keys)
            self.assertIn('if key = "OK"', keys)
            self.assertIn("requestPlaybackControl()", keys)
            self.assertIn('if key <> "up" and key <> "down" then return false', keys)
            self.assertIn("m.top.narrationFontLevel = level + 1", keys)
            self.assertIn("m.top.narrationFontLevel = level - 1", keys)
            fit = scene.split("sub layoutPassage()", 1)[1].split("end sub", 1)[0]
            self.assertIn("bounds = m.narration.localBoundingRect()", fit)
            self.assertIn("for attempt = 1 to 8", fit)
            self.assertIn("m.narration.width = m.passageWidth / candidate", fit)
            self.assertIn("bounds.height * candidate <= m.passageHeight and bounds.width * candidate <= m.passageWidth", fit)
            self.assertIn("factor = m.passageHeight / bounds.height", fit)
            self.assertIn("factor = m.passageWidth / bounds.width", fit)
            self.assertIn("m.narration.scale = [factor, factor]", fit)
            self.assertIn("(m.passageWidth - width * factor) / 2.0", fit)
            self.assertIn("(m.passageHeight - bounds.height * factor) / 2.0", fit)
            self.assertNotIn("m.narration.text =", fit)
            self.assertNotIn("remoteAudio", fit)
            self.assertNotIn("m.top.narrationFontLevel =", fit)
            self.assertIn("command.seek.ToStr()", scene)
            self.assertIn("cue.start_ms.ToStr()", scene)
            self.assertIn("cue.end_ms.ToStr()", scene)

    def test_narration_fit_resets_to_preferred_size_and_skips_identical_frames(self):
        with tempfile.TemporaryDirectory() as directory:
            for mode in ("demo", "live"):
                path = Path(directory) / (mode + ".zip")
                if mode == "demo":
                    build("192.168.1.10", 8765, path)
                else:
                    build_live("https://example.test", path)
                with ZipFile(path) as archive:
                    scene = archive.read("components/ReadAlongScene.brs").decode("utf-8")
                    main = archive.read("source/main.brs").decode("utf-8")
                show = scene.split("sub showPassage(", 1)[1].split("end sub", 1)[0]
                self.assertLess(show.index("if key = m.passageKey and text = m.passageText then return"),
                                show.index("m.narration.text = text"))
                self.assertIn("layoutPassage()", show)
                fit = scene.split("sub layoutPassage()", 1)[1].split("end sub", 1)[0]
                self.assertLess(fit.index("m.narration.scale = [1.0, 1.0]"),
                                fit.index("bounds = m.narration.localBoundingRect()"))
                self.assertLess(fit.index("m.narration.width = m.passageWidth"),
                                fit.index('if m.passageText = "" then return'))
                self.assertIn("factor = 1.0", fit)
                font = scene.split("sub applyNarrationFont()", 1)[1].split("end sub", 1)[0]
                self.assertIn("m.narration.font = m.narrationFonts[level]", font)
                self.assertIn("layoutPassage()", font)
                self.assertIn('registry.Write("narration_font_level", levels[level])', main)

    def test_no_argument_rebuild_preserves_receiver(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "receiver.zip"
            _, first = build_live("http://192.168.1.10:8765", path, True)
            config = existing_config(path)
            _, second = generate(output=path, prompt=lambda _: self.fail("Unexpected prompt"))
            self.assertEqual(first, second)
            self.assertEqual(existing_config(path), config)
            with ZipFile(path) as archive:
                self.assertIsNone(archive.testzip())

    def test_first_run_and_explicit_server(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "receiver.zip"
            answers = iter(["http://192.168.1.10:8765", "y"])
            generate(output=path, prompt=lambda _: next(answers))
            previous = existing_config(path)
            generate("https://example.test", output=path)
            current = existing_config(path)
            self.assertEqual(current[0], "https://example.test")
            self.assertNotEqual(previous[1], current[1])

    def test_http_declined_and_corrupt_zip(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "receiver.zip"
            answers = iter(["http://192.168.1.10:8765", "n"])
            with self.assertRaises(ValueError):
                generate(output=path, prompt=lambda _: next(answers))
            self.assertFalse(path.exists())
            path.write_bytes(b"invalid")
            with self.assertRaises(ValueError):
                generate(output=path, prompt=lambda _: self.fail("Unexpected prompt"))
            self.assertEqual(path.read_bytes(), b"invalid")


if __name__ == "__main__":
    unittest.main()
