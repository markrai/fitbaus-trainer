import argparse
import hashlib
import subprocess
import tempfile
import zipfile
from pathlib import Path

import history_bundle


def main():
    parser = argparse.ArgumentParser(description="Audit private FitBaus history with the original phone qualification readers")
    parser.add_argument("bundle", type=Path)
    args = parser.parse_args()
    archive = history_bundle.outside_repo(args.bundle)
    manifest = history_bundle.verify(archive)
    script = Path(__file__).with_name("audit-native-fitness-evidence.mjs")
    with tempfile.TemporaryDirectory(prefix="fitbaus-he2-") as directory:
        path = history_bundle.outside_repo(Path(directory) / "workouts.ndjson")
        expected = manifest["members"]["workouts.ndjson"]
        with zipfile.ZipFile(archive) as bundle:
            with bundle.open("workouts.ndjson") as member:
                data = member.read(expected["bytes"] + 1)
        if len(data) != expected["bytes"] or hashlib.sha256(data).hexdigest() != expected["sha256"]:
            raise ValueError("Verified workout member changed")
        path.write_bytes(data)
        return subprocess.run(["node", str(script), str(path)], cwd=history_bundle.REPO, check=False).returncode


if __name__ == "__main__":
    raise SystemExit(main())
