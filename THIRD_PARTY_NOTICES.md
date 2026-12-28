# Third-party code and runtime notices

The Android APK combines the existing 《无尽智斗》 game source with a deliberately small runtime extracted from the official DSH-Go Android release. Please preserve this notice and the license texts under `android-app/src/main/assets/licenses` when sharing a modified build.

## DSH-Go runtime

The PRoot Android binaries and the source Linux runtime came from the arm64 Android APK for [DSH-Go v2.3.3](https://github.com/ccch1mneyyy/dsh-go/releases/tag/v2.3.3). Its complete runtime manifest is included in the test APK assets. The corresponding upstream source is [the v2.3.3 source tree](https://github.com/ccch1mneyyy/dsh-go/tree/v2.3.3). DSH-Go itself is licensed under AGPL-3.0. This wrapper is a separate Android application and does not include DSH-Go's Flutter client.

The selected `libproot.so` and `libproot-loader.so` binaries are PRoot 5.1.107.105. They are licensed under GPL-2.0. The complete PRoot license text is `PRoot-GPL-2.0.txt`. The corresponding source code is the Termux PRoot release [v5.1.107.105](https://github.com/termux/proot/releases/tag/v5.1.107.105), built with the recipes in [termux-packages/packages/proot](https://github.com/termux/termux-packages/tree/master/packages/proot).

`libtalloc.so` is talloc 2.6.0, licensed under LGPL-3.0-or-later. `libandroid-shmem.so` is libandroid-shmem 0.7, distributed with the three-clause BSD notice in `libandroid-shmem-BSD-3-Clause.txt`.

## Node.js and Ubuntu runtime

The arm64 Node.js binary is Node.js v24.22.3 from the DSH-Go runtime. Its combined Node.js and bundled-dependency notices are `Node-NodeJS-ThirdParty-LICENSES.txt`.

The minimal root filesystem uses Ubuntu 24.04.5 glibc and system libraries. It retains only files required to launch the Node binary, resolve DNS and verify TLS certificates. The official Ubuntu package sources for the exact versions are listed in the DSH-Go runtime manifest bundled with the APK. The LGPL-3.0 text for talloc is included as `LGPL-3.0.txt`. Refer to Ubuntu's corresponding source packages and the manifest for the licenses of its glibc and GCC runtime libraries before distributing a binary build.

## Java libraries

- XZ for Java 1.10 by the Tukaani Project, licensed under 0BSD. Source and terms are available at [tukaani-project/xz-java](https://github.com/tukaani-project/xz-java).
- ZXing core 3.5.3 by the ZXing project, licensed under Apache License 2.0. The license text is `Apache-2.0.txt`.

## Game JavaScript dependencies

The game server and production dependency versions come from the committed `package.json` and `package-lock.json` in the exported game snapshot. Their individual package licenses are recorded in the package metadata from npm. The APK includes only the server's production dependencies.

## Source and reproducibility

The source tree in this project contains the Android wrapper, runtime-slimming build scripts, and asset-packaging logic. The exact game files are exported from the chosen Git commit at build time. To reproduce the runtime assets, start with the official DSH-Go v2.3.3 arm64 APK and run `tooling/slim_runtime.py`, which validates the rootfs archive against its embedded checksum before extracting the retained files.
