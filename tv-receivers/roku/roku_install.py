import argparse
import getpass
import json
import re
import secrets
import tempfile
import warnings
from html.parser import HTMLParser
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import (
    HTTPDigestAuthHandler, HTTPPasswordMgrWithDefaultRealm, HTTPRedirectHandler,
    ProxyHandler, Request, build_opener,
)

from demo import lan_address

MAX_RESPONSE = 256 * 1024
MAX_ZIP = 16 * 1024 * 1024


class InstallError(RuntimeError):
    pass


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class InstallerText(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.parts = []
        self.ignored = None

    def handle_starttag(self, tag, attrs):
        if tag in ("script", "style"):
            self.ignored = tag

    def handle_endtag(self, tag):
        if tag == self.ignored:
            self.ignored = None

    def handle_data(self, data):
        if self.ignored is None:
            self.parts.append(data)


def confirm_success(body):
    parser = InstallerText()
    parser.feed(body.decode("utf-8", errors="replace"))
    text = " ".join(" ".join(parser.parts).split())
    if (not re.search(r"\bInstall Success\.?\b", text, re.I)
            or re.search(r"\b(?:install(?:ation)? (?:failed|failure|error)|compilation (?:failed|error)|compile error)\b", text, re.I)):
        raise InstallError("Roku did not confirm Install Success. Check the installer or debug console; the ZIP is retained.")


def install(address, password, archive, *, opener_factory=build_opener):
    address = lan_address(address)
    if not password:
        raise InstallError("Developer password is required.")
    url = "http://" + address + "/plugin_install"
    with Path(archive).open("rb") as handle:
        payload = handle.read(MAX_ZIP + 1)
    if not payload or len(payload) > MAX_ZIP:
        raise InstallError("Receiver ZIP is empty or too large.")
    boundary = "fitbaus-" + secrets.token_hex(24)
    prefix = (
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"mysubmit\"\r\n\r\nInstall\r\n"
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"passwd\"\r\n\r\n\r\n"
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"archive\"; filename=\"roku-readalong-live.zip\"\r\n"
        "Content-Type: application/zip\r\n\r\n"
    ).encode("ascii")
    body = prefix + payload + f"\r\n--{boundary}--\r\n".encode("ascii")
    manager = HTTPPasswordMgrWithDefaultRealm()
    manager.add_password(None, url, "rokudev", password)
    opener = opener_factory(ProxyHandler({}), NoRedirect(), HTTPDigestAuthHandler(manager))
    request = Request(url, data=body, headers={
        "Content-Type": "multipart/form-data; boundary=" + boundary,
        "Accept": "text/html",
    }, method="POST")
    try:
        with opener.open(request, timeout=60) as response:
            if response.status != 200:
                raise InstallError("Unexpected Roku installer HTTP status.")
            result = response.read(MAX_RESPONSE + 1)
    except HTTPError as error:
        if error.code == 401:
            raise InstallError("Roku rejected the developer credentials.") from None
        raise InstallError(f"Roku installer HTTP {error.code}; check developer mode and the TV IP.") from None
    except (URLError, OSError, ValueError) as error:
        raise InstallError("Roku installer connection failed or timed out. Installation outcome is unverified.") from None
    if len(result) > MAX_RESPONSE:
        raise InstallError("Roku installer response exceeded the size limit.")
    confirm_success(result)


def remembered_address(path):
    try:
        with path.open("rb") as handle:
            raw = handle.read(512)
            if handle.read(1):
                return ""
        data = json.loads(raw)
        return lan_address(data["roku_ip"])
    except (OSError, ValueError, KeyError, TypeError, argparse.ArgumentTypeError):
        return ""


def remember_address(path, address):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as handle:
        temporary = Path(handle.name)
    try:
        temporary.write_text(json.dumps({"roku_ip": address}) + "\n", encoding="utf-8")
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def upload_prompt(archive, *, prompt=input, secret=getpass.getpass, installer=install):
    print("Installation replaces any existing developer app on the selected Roku.")
    if prompt("Upload to Roku now? [Y/n]: ").strip().lower() not in ("", "y", "yes"):
        return False
    settings = Path(archive).parent / "roku-install.json"
    previous = remembered_address(settings)
    address = lan_address(prompt(f"Roku IP [{previous}]: " if previous else "Roku IP: ").strip() or previous)
    print("Use only your trusted private LAN. Roku developer installation uses HTTP Digest, not TLS.")
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        password = secret("Developer password: ")
    print("Uploading receiver to " + address + "...")
    installer(address, password, archive)
    try:
        remember_address(settings, address)
    except OSError:
        print("Installation succeeded, but the Roku IP could not be saved.")
    print("INSTALL SUCCESS")
    return True
