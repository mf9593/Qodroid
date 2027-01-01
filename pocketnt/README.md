# Embedded PocketNT (v0.6.0)

This module vendors [PocketNT](https://github.com/everettjf/PocketNT) 0.6.0 so Qodroid can
run ARM64 Windows executables directly on Android without booting a full VM.

- License: GPL-3.0 (see `LICENSE`). Embedding it means the combined Qodroid APK must be
  distributed under GPL-3.0 terms.
- Android source: `src/main/java/com/pocketnt/app` (copied from PocketNT 0.6.0, with the
  string resource names prefixed `pnt_` to avoid collisions with Qodroid and the
  self-update version pinned to 0.6.0). Qodroid also keeps its embedding/local
  customizations in this module: `--no-host-root`, two-folder D: drive, built-in Edge /
  Program Files (x86) detection, WinKeyboard/API37 pointer capture, the PocketNTBridge
  session bridge, `pnt_` resources and keyboard/UI tweaks.
- Windows-side helpers: `src/main/assets/pnt*.dll`, `pntshell.exe`, `pntvk.json` (from
  PocketNT 0.6.0's Zig-built guest artifacts).
- Native binaries: `src/main/jniLibs/arm64-v8a/libpocketnt.so`, `libpntgpu.so`,
  `libpntsound.so`, `libpntsetup.so`, `libpntvk.so`, `libpntbuf.so`. They were rebuilt from
  the PocketNT 0.6.0 source (plus Qodroid's local kernel compatibility fixes and setup IE
  extraction) with Android NDK r27d (`ANDROID_PLATFORM=android-29`), arm64-v8a, Release,
  and linked with `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384` so every LOAD
  segment is 16 KB-page aligned.

Hard requirements enforced by PocketNT: Android 10+ (API 29), arm64, 4 KB kernel pages,
and a Windows 11 ARM64 installation image (`.esd`, `.iso`, `.wim` or a prebuilt
`rootfs.tar`). The Windows image is never bundled; PocketNT's setup screen reuses an image
already present in `Download/PocketNT` or lets the user pick one.
