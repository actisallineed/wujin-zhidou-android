from __future__ import annotations

import argparse
import hashlib
import json
import zipfile
from pathlib import Path


LIBRARIES = {
    "libproot.so",
    "libproot-loader.so",
    "libtalloc.so",
    "libandroid-shmem.so",
}


def main() -> int:
    parser = argparse.ArgumentParser(description="Extract and checksum the PRoot libraries from DSH-Go.")
    parser.add_argument("apk", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)

    with zipfile.ZipFile(args.apk) as apk:
        manifest = json.loads(apk.read("assets/runtime/manifest.json"))
        if manifest.get("abi") != "arm64-v8a" or manifest.get("prootVersion") != "5.1.107.105":
            raise RuntimeError("The DSH-Go release does not contain the expected arm64 PRoot runtime.")
        jni = manifest["jniLibs"]
        for name in sorted(LIBRARIES):
            entry = f"lib/arm64-v8a/{name}"
            metadata = jni[name]
            info = apk.getinfo(entry)
            if info.file_size != metadata["bytes"]:
                raise RuntimeError(f"Size mismatch for {entry}")
            digest = hashlib.sha256()
            destination = args.output / name
            with apk.open(info) as source, destination.open("wb") as target:
                for chunk in iter(lambda: source.read(256 * 1024), b""):
                    digest.update(chunk)
                    target.write(chunk)
            if digest.hexdigest() != metadata["sha256"]:
                destination.unlink(missing_ok=True)
                raise RuntimeError(f"Checksum mismatch for {entry}")
            print(f"Verified {name} ({metadata['bytes']:,} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
