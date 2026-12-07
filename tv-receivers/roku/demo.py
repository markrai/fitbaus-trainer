import argparse
import ipaddress
import json
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
import time
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parent
OUTPUT = ROOT.parent.parent / "deploy" / "roku-readalong-demo.zip"
NETWORKS = tuple(ipaddress.IPv4Network(n) for n in (
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"))
FILES = (
    "manifest", "source/main.brs", "components/ReadAlongScene.xml",
    "components/ReadAlongScene.brs", "components/FrameReader.xml",
    "components/FrameReader.brs", "components/RemoteAudio.brs",
    "components/BookCoverReader.xml", "components/BookCoverReader.brs",
    "images/channel-icon-hd.png", "images/channel-icon-fhd.png", "images/progress-thumb.png",
)
CUES = (
    "Welcome to FitBaus Audiobooks. Your audiobook narration will appear here.",
    "This is a live demonstration. Your television is receiving text over the local network.",
    "Audio remains on your existing playback device. The television is only a display.",
    "The display will reconnect automatically if the demonstration server becomes available again.",
)


def lan_address(value):
    try:
        address = ipaddress.IPv4Address(value)
    except ipaddress.AddressValueError as error:
        raise argparse.ArgumentTypeError("Enter a private IPv4 LAN address") from error
    if not any(address in network for network in NETWORKS):
        raise argparse.ArgumentTypeError("Enter a private IPv4 LAN address")
    return str(address)


def port_number(value):
    try:
        port = int(value)
    except ValueError as error:
        raise argparse.ArgumentTypeError("Enter a valid port") from error
    if not 1024 <= port <= 65535:
        raise argparse.ArgumentTypeError("Use a port from 1024 to 65535")
    return port


def build(host, port, output=OUTPUT):
    output.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(output, "w", compression=ZIP_DEFLATED) as archive:
        for name in FILES:
            archive.write(ROOT / name, name)
        archive.writestr("config.json", json.dumps({
            "url": f"http://{host}:{port}/frame"
        }))
    return output


def snapshot(elapsed):
    cycle = int(max(0, elapsed)) % 48
    if cycle < 24:
        position = cycle
        status = "LIVE DEMO"
    elif cycle < 32:
        position = 23
        status = "PAUSED · DEMO"
    else:
        position = cycle - 32
        status = "LIVE DEMO · AFTER SEEK"
    return {
        "schema": "fitbaus.roku.demo/v1",
        "title": "FitBaus Audiobooks",
        "author": "Local receiver demonstration",
        "clock": f"00:{position:02d} / 00:24",
        "narration": CUES[position // 6],
        "summary": "Synthetic narration only. No audiobook data is being transmitted.",
        "status": status,
        "progress": position * 1000 // 24,
    }


class DemoHandler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(3)

    def do_GET(self):
        if self.path != "/frame":
            self.send_error(404)
            return
        body = json.dumps(snapshot(time.monotonic() - self.server.started)).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format, *args):
        pass


def main():
    parser = argparse.ArgumentParser(description="Synthetic local Roku receiver demo")
    parser.add_argument("action", choices=("build", "serve", "demo"))
    parser.add_argument("--host", required=True, type=lan_address)
    parser.add_argument("--port", default=8765, type=port_number)
    args = parser.parse_args()
    if args.action in ("build", "demo"):
        print("Roku sideload ZIP:", build(args.host, args.port), flush=True)
    if args.action in ("serve", "demo"):
        with HTTPServer((args.host, args.port), DemoHandler) as server:
            server.started = time.monotonic()
            print(f"Synthetic demo: http://{args.host}:{args.port}/frame", flush=True)
            print("Ctrl+C to stop.", flush=True)
            try:
                server.serve_forever()
            except KeyboardInterrupt:
                pass


if __name__ == "__main__":
    main()
