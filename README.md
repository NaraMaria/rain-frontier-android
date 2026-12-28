# Rain Frontier for Android

> Android launcher and compatibility runtime overlay for Rain Frontier, built on top of `Winlator-Ludashi` (GPL-3.0).

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)

## About

This repository provides the source overlay, patches, and build scripts applied on top of [`StevenMXZ/Winlator-Ludashi`](https://github.com/StevenMXZ/Winlator-Ludashi) (pinned at commit `0cd1965`).

It does **not** include game files, launcher installers, proprietary Windows DLLs, or signing keys.

## Variants

| Output File | Package ID | Label |
| --- | --- | --- |
| `RainFrontier-Standard.apk` | `com.rainfrontier.android` | `Rain Frontier` |
| `RainFrontier-Ludashi.apk` | `com.ludashi.benchmark` | `Rain Frontier` |

## Default Storage Paths

| Path | Purpose |
| --- | --- |
| `Internal Storage/Rain Frontier/Launcher/` | Extracted launcher `.pak` and UI files |
| `Internal Storage/Rain Frontier/Client/` | Game client files |
| `Internal Storage/Rain Frontier/Fonts/` | Optional user-supplied `consolas.ttf` / `msgothic.ttc` |

## Prerequisites

- Android SDK (`compileSdk 35`, `build-tools 36.0.0`)
- Android NDK `27.2.12479018`
- JDK 17
- `python3`, `curl`, `unzip`, `zstd`
- [`StevenMXZ/Winlator-Ludashi`](https://github.com/StevenMXZ/Winlator-Ludashi) cloned at commit `0cd1965` in `upstream/winlator-ludashi/`
- Prepared launcher assets directory (`libnode.so`, `libzmq.so`, `libzmq_addon.so`, `assets/launcher/`, `assets/fonts/ipag.ttf`, `assets/THIRD_PARTY_LICENSES.txt`)

## Building

```bash
export ANDROID_HOME=/path/to/android-sdk
export RAIN_ASSETS_ROOT=/path/to/launcher-assets
# Optional: path to dxvk-2.4.1.tzst for native D3D8 support
export DXVK_241_TZST=/path/to/dxvk-2.4.1.tzst

# Build both variants
./sync_and_build_ludashi.sh both

# Or a single variant
./sync_and_build_ludashi.sh standard
./sync_and_build_ludashi.sh ludashi
```

Build outputs are written to `build/RainFrontier-Standard.apk` and `build/RainFrontier-Ludashi.apk`.

### Release Signing

Sign APKs in place using a local private keystore:

```bash
./sign_release.sh
```

By default, the keystore is stored outside the repository at `~/.rain-frontier/release.p12`. Never commit `.jks`, `.p12`, or `.keystore` files.

## License & Third-Party Credits

This repository and its modifications to `Winlator-Ludashi` are licensed under the **GNU General Public License v3.0** — see [LICENSE](LICENSE).

| Component | License | Upstream |
| --- | --- | --- |
| Winlator-Ludashi (`0cd1965`) | GPL-3.0 | https://github.com/StevenMXZ/Winlator-Ludashi |
| Wine / Proton | LGPL-2.1+ | https://www.winehq.org |
| FEXCore / Box64 | MIT | https://github.com/FEX-Emu/FEX / https://github.com/ptitSeb/box64 |
| DXVK / D8VK / VKD3D | zlib / LGPL-2.1 | https://github.com/doitsujin/dxvk |
| d3d8to9 | BSD-2-Clause | https://github.com/crosire/d3d8to9 |
| Mesa Turnip / Freedreno | MIT | https://gitlab.freedesktop.org/mesa/mesa |
| JimVulkan mali-panvk (`v1.7.0`) | MIT | https://github.com/JimVulkan/mali-panvk |
| libadrenotools & linkernsbypass | BSD-2-Clause | https://github.com/bylaws/libadrenotools |
| Xidi (`rain_src/gamepad_fix/*.dll`) | BSD-3-Clause | https://github.com/samuelgr/Xidi |
| IPA Gothic (`ipag.ttf`, unmodified) | IPA Font License v1.0 | https://moji.or.jp/ipafont/ |
| nodejs-mobile | MIT | https://github.com/nodejs-mobile/nodejs-mobile |
| ZeroMQ (`libzmq`) | MPL-2.0 | https://github.com/zeromq/libzmq |
| node-addon-api | MIT | https://github.com/nodejs/node-addon-api |
| LZMA SDK (`rain_src/cpp/rainlauncher/lzma/`) | Public Domain | https://www.7-zip.org/sdk.html |
| libogg / libvorbis | BSD-3-Clause | https://xiph.org/downloads/ |
| stb_image | MIT / Public Domain | https://github.com/nothings/stb |
| LLVM `libc++_shared.so` | Apache-2.0 w/ LLVM-exception | https://llvm.org |

Full license notices are included in the built APKs at `assets/THIRD_PARTY_LICENSES.txt` and available in-app via **Dashboard → System → Open-Source Credits**.

## Disclaimer

This is an unofficial community project and is not affiliated with Capcom or the `Winlator-Ludashi` maintainers. Users are responsible for supplying their own legitimate game files.
