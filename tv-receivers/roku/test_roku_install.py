import io
import json
import tempfile
import unittest
from pathlib import Path
from urllib.error import HTTPError

from roku_install import InstallError, NoRedirect, confirm_success, install, remembered_address, upload_prompt


class Response(io.BytesIO):
    status = 200


class RokuInstallerTests(unittest.TestCase):
    def test_success_requires_explicit_installer_confirmation(self):
        confirm_success(b'<font color="red">Application Received: 123 bytes stored.<br>Install Success.</font>')
        for body in (b"Application Received: 123 bytes stored.", b"Install failed", b"<script>Install Success.</script>",
                     b"Install Success. Compilation failed", b"<html>Developer login</html>"):
            with self.assertRaises(InstallError):
                confirm_success(body)

    def test_digest_multipart_and_no_proxy(self):
        with tempfile.TemporaryDirectory() as directory:
            archive = Path(directory) / "receiver.zip"
            archive.write_bytes(b"fake zip bytes")
            requests = []

            class Opener:
                def open(self, request, timeout):
                    requests.append(request)
                    self.timeout = timeout
                    return Response(b"<font>Install Success.</font>")

            def factory(proxy, redirect, digest):
                self.assertEqual(proxy.proxies, {})
                self.assertIsInstance(redirect, NoRedirect)
                self.assertEqual(digest.passwd.find_user_password(None, "http://192.168.1.203/plugin_install"),
                                 ("rokudev", "test-secret"))
                return Opener()

            install("192.168.1.203", "test-secret", archive, opener_factory=factory)
            request = requests[0]
            self.assertEqual(request.full_url, "http://192.168.1.203/plugin_install")
            self.assertEqual(request.get_method(), "POST")
            self.assertIn(b'name="mysubmit"\r\n\r\nInstall', request.data)
            self.assertIn(b'name="archive"; filename="roku-readalong-live.zip"', request.data)
            self.assertIn(b"fake zip bytes", request.data)
            self.assertNotIn(b"test-secret", request.data)

    def test_http_200_failure_and_401(self):
        with tempfile.TemporaryDirectory() as directory:
            archive = Path(directory) / "receiver.zip"
            archive.write_bytes(b"zip")

            class Rejected:
                def open(self, request, timeout):
                    raise HTTPError(request.full_url, 401, "Unauthorized", {}, None)

            with self.assertRaisesRegex(InstallError, "credentials"):
                install("192.168.1.203", "secret", archive, opener_factory=lambda *args: Rejected())

    def test_prompt_remembers_only_ip_after_success(self):
        with tempfile.TemporaryDirectory() as directory:
            archive = Path(directory) / "receiver.zip"
            settings = archive.parent / "roku-install.json"
            calls = []
            answers = iter(["", "192.168.1.203"])
            self.assertTrue(upload_prompt(archive, prompt=lambda _: next(answers),
                                          secret=lambda _: "secret", installer=lambda *args: calls.append(args)))
            self.assertEqual(calls, [("192.168.1.203", "secret", archive)])
            self.assertEqual(json.loads(settings.read_text()), {"roku_ip": "192.168.1.203"})
            self.assertEqual(remembered_address(settings), "192.168.1.203")
            answers = iter(["", ""])
            self.assertTrue(upload_prompt(archive, prompt=lambda _: next(answers),
                                          secret=lambda _: "secret", installer=lambda *args: calls.append(args)))
            self.assertEqual(calls[-1][0], "192.168.1.203")
            self.assertFalse(upload_prompt(archive, prompt=lambda _: "n",
                                           secret=lambda _: self.fail("Password prompt on skip"),
                                           installer=lambda *args: self.fail("Upload on skip")))

    def test_failed_upload_does_not_save_address(self):
        with tempfile.TemporaryDirectory() as directory:
            archive = Path(directory) / "receiver.zip"
            answers = iter(["", "192.168.1.203"])
            def fail(*args):
                raise InstallError("failed")
            with self.assertRaises(InstallError):
                upload_prompt(archive, prompt=lambda _: next(answers), secret=lambda _: "secret", installer=fail)
            self.assertFalse((archive.parent / "roku-install.json").exists())


if __name__ == "__main__":
    unittest.main()
