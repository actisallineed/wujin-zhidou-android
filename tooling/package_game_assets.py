from __future__ import annotations

import argparse
import shutil
from pathlib import Path


def main() -> int:
    parser = argparse.ArgumentParser(description="Copy the clean game snapshot into Android APK assets.")
    parser.add_argument("snapshot", type=Path)
    parser.add_argument("assets", type=Path)
    args = parser.parse_args()
    source = args.snapshot.resolve()
    target = args.assets.resolve()
    if not (source / "server.js").is_file() or not (source / "package.json").is_file():
        parser.error("snapshot must be a clean exported game source directory")

    game = target / "game"
    if game.exists():
        shutil.rmtree(game)
    game.mkdir(parents=True, exist_ok=True)
    files = ["server.js", "qr.js", "package.json"]
    for name in files:
        shutil.copy2(source / name, game / name)
    for name in ["src", "public", "node_modules"]:
        shutil.copytree(source / name, game / name, dirs_exist_ok=True)

    scenarios = game / "data" / "scenarios"
    scenarios.mkdir(parents=True, exist_ok=True)
    included = []
    for path in sorted((source / "data" / "scenarios").glob("*.json")):
        shutil.copy2(path, scenarios / path.name)
        included.append(path.name)
    if not included:
        raise RuntimeError("No built-in scenarios were found in the clean game snapshot")

    print(f"Packaged game snapshot {source}")
    print(f"Included {len(included)} built-in scenario(s) and {len(files)} entry/config files")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
