from __future__ import annotations

import argparse
import os
import tempfile
import zipfile
from pathlib import Path


UNCOMPRESSED = {
    "assets/runtime/wujin-rootfs-arm64.tar.xz",
    "lib/arm64-v8a/libproot.so",
    "lib/arm64-v8a/libproot-loader.so",
    "lib/arm64-v8a/libtalloc.so",
    "lib/arm64-v8a/libandroid-shmem.so",
}


def main() -> int:
    parser = argparse.ArgumentParser(description="Store already-compressed and native APK payloads without redundant deflate.")
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    fd, temporary = tempfile.mkstemp(prefix="wujin-apk-", suffix=".apk", dir=args.apk.parent)
    os.close(fd)
    try:
        with zipfile.ZipFile(args.apk, "r") as source, zipfile.ZipFile(temporary, "w") as output:
            names = set(source.namelist())
            missing = sorted(UNCOMPRESSED - names)
            if missing:
                raise RuntimeError("The unsigned APK is missing required payloads: " + ", ".join(missing))
            for info in source.infolist():
                selected = zipfile.ZipInfo(info.filename, info.date_time)
                selected.comment = info.comment
                selected.extra = info.extra
                selected.internal_attr = info.internal_attr
                selected.external_attr = info.external_attr
                selected.create_system = info.create_system
                selected.compress_type = zipfile.ZIP_STORED if info.filename in UNCOMPRESSED else info.compress_type
                selected.flag_bits = info.flag_bits
                selected.volume = info.volume
                output.writestr(selected, source.read(info.filename))
        os.replace(temporary, args.apk)
    except Exception:
        Path(temporary).unlink(missing_ok=True)
        raise
    print("Stored rootfs.xz and four arm64 PRoot libraries without extra ZIP compression.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
