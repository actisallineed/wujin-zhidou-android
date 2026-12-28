from __future__ import annotations

import argparse
import copy
import hashlib
import json
import posixpath
import sys
import tarfile
import zipfile
from pathlib import Path


ROOTFS = "assets/runtime/rootfs-arm64-v8a.tar.xz"
FILES = {
    "etc/group",
    "etc/hosts",
    "etc/ld.so.cache",
    "etc/nsswitch.conf",
    "etc/passwd",
    "etc/resolv.conf",
    "etc/ssl/certs/ca-certificates.crt",
    "etc/ssl/openssl.cnf",
    "opt/node/LICENSE",
    "opt/node/bin/node",
    "usr/bin/env",
    "usr/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1",
    "usr/lib/aarch64-linux-gnu/libc.so.6",
    "usr/lib/aarch64-linux-gnu/libdl.so.2",
    "usr/lib/aarch64-linux-gnu/libgcc_s.so.1",
    "usr/lib/aarch64-linux-gnu/libm.so.6",
    "usr/lib/aarch64-linux-gnu/libnss_dns.so.2",
    "usr/lib/aarch64-linux-gnu/libnss_files.so.2",
    "usr/lib/aarch64-linux-gnu/libpthread.so.0",
    "usr/lib/aarch64-linux-gnu/libresolv.so.2",
    "usr/lib/aarch64-linux-gnu/librt.so.1",
    "usr/lib/aarch64-linux-gnu/libstdc++.so.6.0.33",
    "usr/lib/aarch64-linux-gnu/libz.so.1.3",
}
LINKS = {
    "etc/ssl/cert.pem",
    "lib",
    "usr/lib/aarch64-linux-gnu/libstdc++.so.6",
    "usr/lib/aarch64-linux-gnu/libz.so.1",
    "usr/lib/ld-linux-aarch64.so.1",
    "usr/lib/ssl/cert.pem",
    "usr/lib/ssl/certs",
    "usr/lib/ssl/openssl.cnf",
}
KEEP = FILES | LINKS


def main() -> int:
    parser = argparse.ArgumentParser(description="Extract only Node.js and its runtime libraries from a DSH-Go release APK.")
    parser.add_argument("apk", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if not args.apk.is_file():
        parser.error(f"release APK not found: {args.apk}")

    with zipfile.ZipFile(args.apk) as apk:
        manifest = json.loads(apk.read("assets/runtime/manifest.json"))
        rootfs_member = manifest["rootfs"]
        if manifest.get("abi") != "arm64-v8a":
            raise RuntimeError("The source APK does not contain the arm64 runtime.")
        info = apk.getinfo(f"assets/runtime/{rootfs_member}")
        if info.file_size != manifest["rootfsBytes"]:
            raise RuntimeError("The source runtime archive size does not match its manifest.")
        digest = hashlib.sha256()
        with apk.open(info) as stream:
            for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(chunk)
        if digest.hexdigest().lower() != manifest["rootfsSha256"].lower():
            raise RuntimeError("The source runtime archive checksum does not match its manifest.")

        args.output.parent.mkdir(parents=True, exist_ok=True)
        found: set[str] = set()
        try:
            with apk.open(info) as archive, tarfile.open(fileobj=archive, mode="r|xz") as source, tarfile.open(
                args.output, mode="w:xz", preset=6
            ) as target:
                for member in source:
                    if member.name not in KEEP:
                        continue
                    if member.name in found:
                        raise RuntimeError(f"Duplicate runtime entry: {member.name}")
                    if member.name in FILES and not member.isfile():
                        raise RuntimeError(f"Expected regular file in upstream runtime: {member.name}")
                    if member.name in LINKS and not member.issym():
                        raise RuntimeError(f"Expected symlink in upstream runtime: {member.name}")
                    resolved = posixpath.normpath(posixpath.join(posixpath.dirname(member.name), member.linkname))
                    if member.issym() and (member.linkname.startswith("/") or resolved == ".." or resolved.startswith("../")):
                        raise RuntimeError(f"Unexpected symlink target: {member.name} -> {member.linkname}")
                    selected = copy.copy(member)
                    selected.uid = 0
                    selected.gid = 0
                    selected.uname = "root"
                    selected.gname = "root"
                    target.addfile(selected, source.extractfile(member) if member.isfile() else None)
                    found.add(member.name)
                    print(f"Keeping {member.name}", flush=True)
        except Exception:
            args.output.unlink(missing_ok=True)
            raise
        missing = sorted(KEEP - found)
        if missing:
            args.output.unlink(missing_ok=True)
            raise RuntimeError("Required runtime paths are missing: " + ", ".join(missing))

    print(f"Verified DSH-Go {manifest['runtimeVersion']} arm64 rootfs checksum {digest.hexdigest()}")
    print(f"Retained {len(found)} Node/runtime paths in {args.output.stat().st_size:,} bytes")
    for stale in args.output.parent.glob("rootfs-arm64-v8a.tar.xz"):
        if stale.resolve() != args.output.resolve():
            stale.unlink()
    info = {
        "sourceProject": "ccch1mneyyy/dsh-go",
        "sourceRelease": "v2.3.3",
        "sourceUrl": "https://github.com/ccch1mneyyy/dsh-go/releases/tag/v2.3.3",
        "runtimeVersion": manifest["runtimeVersion"],
        "abi": manifest["abi"],
        "nodeVersion": manifest["nodeVersion"],
        "prootVersion": manifest["prootVersion"],
        "ubuntuVersion": manifest["ubuntuVersion"],
        "upstreamRootfsSha256": manifest["rootfsSha256"],
        "packedRootfsBytes": args.output.stat().st_size,
        "retainedPaths": sorted(found),
    }
    (args.output.parent / "runtime-source.json").write_text(json.dumps(info, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, RuntimeError, KeyError, zipfile.BadZipFile, tarfile.TarError) as error:
        print(f"slim_runtime: {error}", file=sys.stderr)
        sys.exit(1)
