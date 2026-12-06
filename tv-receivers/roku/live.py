import argparse
import hashlib
import json
import secrets
from pathlib import Path
from urllib.parse import urlsplit
from zipfile import ZIP_DEFLATED, ZipFile

from demo import FILES, ROOT, lan_address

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


def build_live(origin, output=OUTPUT, allow_cleartext=False):
    origin = validate_origin(origin, allow_cleartext)
    token = "tv_" + secrets.token_hex(16)
    label = hashlib.sha256(token.encode("ascii")).hexdigest()[-6:].upper()
    output.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(output, "w", compression=ZIP_DEFLATED) as archive:
        for name in FILES:
            archive.write(ROOT / name, name)
        archive.writestr("config.json", json.dumps({
            "mode": "live", "url": origin + "/v1/display/frame",
            "token": token, "label": label,
        }))
    return output, label


def main():
    parser = argparse.ArgumentParser(description="Build a private Fitbaus Roku receiver")
    parser.add_argument("--server", required=True)
    parser.add_argument("--allow-cleartext", action="store_true")
    args = parser.parse_args()
    try:
        output, label = build_live(args.server, allow_cleartext=args.allow_cleartext)
    except (ValueError, argparse.ArgumentTypeError) as error:
        parser.error(str(error))
    print("Roku sideload ZIP:", output)
    print("Display name: Roku ·", label)
    print("Keep the ZIP private; it contains the receiver credential.")


if __name__ == "__main__":
    main()
