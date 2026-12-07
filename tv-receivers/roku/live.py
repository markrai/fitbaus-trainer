import argparse
import hashlib
import json
import secrets
import re
import tempfile
from pathlib import Path
from urllib.parse import urlsplit
from zipfile import ZIP_DEFLATED, BadZipFile, ZipFile

from demo import FILES, ROOT, lan_address
from roku_install import InstallError, upload_prompt
from getpass import GetPassWarning

OUTPUT = ROOT.parent.parent / "deploy" / "roku-readalong-live.zip"


def validate_origin(value, allow_cleartext=False):
    parsed = urlsplit(value)
    if (parsed.scheme not in ("http", "https") or not parsed.hostname or
            parsed.username is not None or parsed.password is not None or
            parsed.path not in ("", "/") or parsed.query or parsed.fragment or
            parsed.port == 0 or any(c.isspace() for c in value)):
        raise ValueError("Use the configured Transcriber origin without a path")
    if parsed.scheme == "http":
        if not allow_cleartext:
            raise ValueError("Private LAN HTTP requires --allow-cleartext")
        lan_address(parsed.hostname)
    return parsed.scheme + "://" + parsed.netloc


def existing_config(output=OUTPUT):
    with ZipFile(output) as archive:
        entries = [entry for entry in archive.infolist() if entry.filename == "config.json"]
        if len(entries) != 1 or entries[0].file_size > 4096:
            raise ValueError("Invalid receiver configuration")
        config = json.loads(archive.read(entries[0]))
    if not isinstance(config, dict) or set(config) != {"mode", "url", "token", "label"}:
        raise ValueError("Invalid receiver configuration")
    if config["mode"] != "live" or not isinstance(config["url"], str):
        raise ValueError("Not a live receiver package")
    suffix = "/v1/display/frame"
    if not config["url"].endswith(suffix):
        raise ValueError("Invalid receiver endpoint")
    origin = validate_origin(config["url"][:-len(suffix)], allow_cleartext=True)
    token = config["token"]
    if not isinstance(token, str) or not re.fullmatch(r"tv_[0-9a-f]{32}", token):
        raise ValueError("Invalid receiver credential")
    if config["label"] != hashlib.sha256(token.encode("ascii")).hexdigest()[-6:].upper():
        raise ValueError("Invalid receiver label")
    return origin, token


def build_live(origin, output=OUTPUT, allow_cleartext=False, *, token=None):
    origin = validate_origin(origin, allow_cleartext)
    if token is None:
        token = "tv_" + secrets.token_hex(16)
    if not isinstance(token, str) or not re.fullmatch(r"tv_[0-9a-f]{32}", token):
        raise ValueError("Invalid receiver credential")
    label = hashlib.sha256(token.encode("ascii")).hexdigest()[-6:].upper()
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=output.parent, suffix=".zip", delete=False) as handle:
        temporary = Path(handle.name)
    try:
        with ZipFile(temporary, "w", compression=ZIP_DEFLATED) as archive:
            for name in FILES:
                archive.write(ROOT / name, name)
            archive.writestr("config.json", json.dumps({
                "mode": "live", "url": origin + "/v1/display/frame",
                "token": token, "label": label,
            }))
        temporary.replace(output)
    finally:
        temporary.unlink(missing_ok=True)
    return output, label


def generate(server=None, allow_cleartext=False, *, output=OUTPUT, prompt=input):
    token = None
    if server is None:
        if output.exists():
            try:
                server, token = existing_config(output)
            except (OSError, ValueError, TypeError, KeyError, BadZipFile, RuntimeError) as error:
                raise ValueError("Cannot reuse existing ZIP. Supply --server explicitly to regenerate it.") from error
            allow_cleartext = server.startswith("http://")
            print("Reusing receiver settings:", server)
        else:
            server = prompt("Transcriber server URL (e.g. https://server.example): ").strip()
            if server.startswith("http://") and not allow_cleartext:
                print("HTTP sends narration and receiver credentials without encryption.")
                allow_cleartext = prompt("Use HTTP on your trusted private LAN? [y/N]: ").strip().lower() == "y"
    return build_live(server, output, allow_cleartext=allow_cleartext, token=token)


def main():
    parser = argparse.ArgumentParser(description="Build a private Fitbaus Roku receiver; no arguments reuse the existing ZIP or prompt for initial setup")
    parser.add_argument("--server", help="Set a new Transcriber origin and generate a new receiver identity")
    parser.add_argument("--allow-cleartext", action="store_true")
    parser.add_argument("--upload-prompt", action="store_true", help="Offer to install the generated ZIP on a Roku")
    parser.add_argument("--zip-only", action="store_true", help="Generate without any Roku installation prompt")
    args = parser.parse_args()
    try:
        output, label = generate(args.server, args.allow_cleartext)
    except (ValueError, argparse.ArgumentTypeError, OSError, EOFError) as error:
        parser.error(str(error))
    print("Roku sideload ZIP:", output)
    print("Display name: Roku ·", label)
    print("Keep the ZIP private; it contains the receiver credential.")
    if args.upload_prompt and not args.zip_only:
        try:
            if upload_prompt(output):
                return 0
        except (InstallError, argparse.ArgumentTypeError, OSError, EOFError, GetPassWarning, ValueError) as error:
            parser.exit(1, f"Installation not confirmed: {error}\nZIP retained: {output}\n")
        except KeyboardInterrupt:
            parser.exit(130, f"Installation interrupted; outcome unverified. ZIP retained: {output}\n")
    print("Upload the ZIP using the Roku Development Application Installer.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
