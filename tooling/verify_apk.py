from __future__ import annotations

import argparse
import hashlib
import json
import tarfile
import zipfile
from pathlib import Path, PurePosixPath


ROOTFS = "assets/runtime/wujin-rootfs-arm64.tar.xz"
GAME_VERSION = "3.4.0"
GAME_BUILD_ID = b"v3.4.0-2abc3b4"
NATIVE = {
    "lib/arm64-v8a/libandroid-shmem.so": "84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731",
    "lib/arm64-v8a/libproot-loader.so": "1da54355333cca3fb6ee10e3b82a24df24fb230c99241ce83809bf9e240609b5",
    "lib/arm64-v8a/libproot.so": "052423fcc8a4c8c67f7b438ef9970f4c2360a37d9cb7c06f863aaeaa2473c2bd",
    "lib/arm64-v8a/libtalloc.so": "17e06b4ce2556d2f644730e2ed5484ea2162e2ac6875e45dda6ac6f571624874",
}
REQUIRED = {
    "assets/runtime/runtime-source.json",
    ROOTFS,
    "assets/game/server.js",
    "assets/game/package.json",
    "assets/game/src/room.js",
    "assets/game/node_modules/express/package.json",
    "assets/game/node_modules/ws/package.json",
    "assets/game/node_modules/qrcode/package.json",
    "assets/game/data/scenarios/mei-xia-che-de-ren.json",
    "assets/game/data/scenarios/qing-si-zhe-an-ling.json",
    "assets/game/data/scenarios/shuangyuan.json",
    "res/drawable-nodpi-v4/ic_launcher_bitmap.jpg",
    "res/drawable/ic_launcher.xml",
    "assets/licenses/Apache-2.0.txt",
    "assets/licenses/LGPL-2.1.txt",
    "assets/licenses/LGPL-3.0.txt",
    "assets/licenses/XZ-Java-0BSD.txt",
    "assets/licenses/Node-NodeJS-ThirdParty-LICENSES.txt",
    "assets/licenses/libandroid-shmem-BSD-3-Clause.txt",
    "assets/licenses/PRoot-GPL-2.0.txt",
    "assets/licenses/GPL-3.0.txt",
    "assets/licenses/AGPL-3.0.txt",
}
SCENARIOS = {
    "assets/game/data/scenarios/mei-xia-che-de-ren.json",
    "assets/game/data/scenarios/qing-si-zhe-an-ling.json",
    "assets/game/data/scenarios/shuangyuan.json",
}


def main() -> int:
    parser = argparse.ArgumentParser(description="Check the exact payload and runtime included in an unsigned/signed test APK.")
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    with zipfile.ZipFile(args.apk) as apk:
        names = set(apk.namelist())
        missing = sorted(REQUIRED - names)
        if missing:
            raise RuntimeError("APK is missing required entries: " + ", ".join(missing))
        forbidden = sorted(name for name in names if name.endswith(".env") or name.startswith("assets/dsh/") or name.startswith("assets/flutter_assets/"))
        if forbidden:
            raise RuntimeError("APK contains private or unrelated assets: " + ", ".join(forbidden))
        stale = "assets/runtime/rootfs-arm64-v8a.tar.xz"
        if stale in names:
            raise RuntimeError("APK accidentally contains the old duplicate full runtime archive.")
        room_states = sorted(name for name in names if name.startswith("assets/game/data/rooms/") and name.endswith(".json"))
        if room_states:
            raise RuntimeError("APK contains generated room saves or host tokens: " + ", ".join(room_states))
        actual_scenarios = {name for name in names if name.startswith("assets/game/data/scenarios/") and name.endswith(".json")}
        if actual_scenarios != SCENARIOS:
            raise RuntimeError("APK built-in scenario set is not the expected committed snapshot.")
        game = json.loads(apk.read("assets/game/package.json"))
        if game.get("version") != GAME_VERSION:
            raise RuntimeError(f"APK game source is {game.get('version')!r}, expected {GAME_VERSION}.")
        if GAME_BUILD_ID not in apk.read("classes.dex"):
            raise RuntimeError("APK installer is not pinned to the expected v3.3.0 game snapshot.")

        rootfs = apk.getinfo(ROOTFS)
        if rootfs.compress_type != zipfile.ZIP_STORED:
            raise RuntimeError("The already-xz-compressed rootfs has redundant APK deflate compression.")
        runtime = json.loads(apk.read("assets/runtime/runtime-source.json"))
        if runtime["sourceRelease"] != "v2.3.3" or runtime["abi"] != "arm64-v8a":
            raise RuntimeError("APK runtime source is not the expected DSH-Go v2.3.3 arm64 release.")
        with apk.open(ROOTFS) as stream, tarfile.open(fileobj=stream, mode="r|xz") as archive:
            embedded = {member.name for member in archive}
        expected = set(runtime["retainedPaths"])
        if embedded != expected:
            raise RuntimeError("Trimmed Node.js rootfs differs from its asset manifest.")
        if "usr/bin/env" not in embedded:
            raise RuntimeError("Trimmed Node.js rootfs is missing the env utility required by the Android launcher.")
        if any("flutter" in path or "onnx" in path or "speech" in path or "/opt/dsh/" in path for path in embedded):
            raise RuntimeError("Unneeded DSH-Go runtime content remains in the trimmed rootfs.")

        for name, digest in NATIVE.items():
            info = apk.getinfo(name)
            if info.compress_type != zipfile.ZIP_STORED:
                raise RuntimeError(f"Native runtime library is compressed: {name}")
            h = hashlib.sha256()
            with apk.open(info) as stream:
                for chunk in iter(lambda: stream.read(128 * 1024), b""):
                    h.update(chunk)
            if h.hexdigest() != digest:
                raise RuntimeError(f"Native runtime library checksum failed: {name}")
            if not PurePosixPath(name).is_relative_to("lib/arm64-v8a"):
                raise RuntimeError(f"Native library is outside the expected ABI directory: {name}")

    print(f"Verified APK assets: {len(names)} entries, {len(SCENARIOS)} scenarios, DSH-Go {runtime['sourceRelease']} minimal arm64 runtime")
    print(f"APK size: {args.apk.stat().st_size:,} bytes")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, RuntimeError, KeyError, zipfile.BadZipFile, tarfile.TarError) as error:
        print(f"verify_apk: {error}")
        raise SystemExit(1)
