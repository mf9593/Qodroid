<p align="right">
  <a href="README.md">简体中文</a> · <b>English</b>
</p>

<div align="center">

<img src="docs/qodroid-logo.png" alt="Qodroid" width="112" />

# Qodroid

**Run real Linux and Windows virtual machines on your Android phone — no root required.**

Qodroid is a modified fork of [ExTV/Podroid](https://github.com/ExTV/Podroid) (GPL v2, package `com.pxkf.qodroid`). It runs a real Alpine Linux VM with its own kernel on arm64 phones, and boots Windows 11 ARM64 from your own disk image.

The default engine is **henge**, an ARM64→ARM64 accelerator that translates guest code 1:1 and runs it directly on the phone's cores — no root and no `/dev/kvm`. On a Snapdragon 8 Elite it reaches about **40–50% of native single-core** and **50% at 4 threads**, several times faster than pure software emulation. Engine patches are open (GPL-2.0) at [mf9593/qemu-henge](https://github.com/mf9593/qemu-henge).

[![License: GPL v2](https://img.shields.io/badge/license-GPLv2-blue?style=flat-square)](LICENSE)
![Android 8+](https://img.shields.io/badge/Android-8%2B-3DDC84?style=flat-square&logo=android&logoColor=white)
![arm64](https://img.shields.io/badge/arch-arm64-orange?style=flat-square)
![No root](https://img.shields.io/badge/root-not%20required-22c55e?style=flat-square)

[**Download APK**](https://github.com/mf9593/Qodroid/releases/latest) · [**Website**](https://mf9593.github.io/Qodroid/) · [**Documentation**](https://mf9593.github.io/Qodroid/docs/guide/) · [**Upstream Podroid**](https://github.com/ExTV/Podroid)

</div>

## Screenshots

<table>
  <tr>
    <td align="center" width="50%">
      <img src="img/screenshot-1.jpg" width="260" alt="Qodroid home screen" /><br />
      <sub>Home: choose Linux or Windows and start the VM</sub>
    </td>
    <td align="center" width="50%">
      <img src="img/screenshot-2.jpg" width="260" alt="Qodroid terminal screen" /><br />
      <sub>Terminal: xterm-256color with a shortcut bar</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="img/screenshot-3.jpg" width="260" alt="Qodroid files screen" /><br />
      <sub>Files: browse the Linux filesystem</sub>
    </td>
    <td align="center" width="50%">
      <img src="img/screenshot-4.jpg" width="260" alt="Qodroid settings screen" /><br />
      <sub>Settings: theme, language, and VM resources</sub>
    </td>
  </tr>
</table>

<sub>Screenshots show the Chinese UI; English is available in the app.</sub>

## What is this?

Qodroid is a full virtual machine that runs on your Android phone — not a chroot, and not proot.

It is based on [ExTV/Podroid](https://github.com/ExTV/Podroid) (GPL v2, package `com.pxkf.qodroid`) and runs Alpine Linux with its own kernel on arm64 phones. Podman / Docker / LXC behave just like they do on a server, and you can boot Windows 11 ARM64 (or an x86_64 image) from your own disk. A built-in terminal, X11 / VNC desktop viewer, and container management are ready out of the box.

## Features

- **A real Linux VM**: Alpine Linux with a custom kernel, `apk` package management, and persistent system and data.
- **Windows VM**: boot Windows 11 ARM64 (or an x86_64 image) from your own disk with UEFI firmware, virtio storage, and the built-in VNC desktop viewer.
- **Near-native henge acceleration (default)**: guest ARM64 code is translated 1:1 and executed directly on the host cores — no root, no `/dev/kvm`, any ARM64 device. ~40–50% of native single-core and ~50% at 4 threads (sysbench, 4 vCPU / 4 GB guest).
- **Three engines**: henge (default), QEMU TCG (compatibility mode), and AVF hardware acceleration on devices that ship pKVM.
- **Built-in terminal**: full xterm-256color, 100+ color themes and a range of monospace fonts, live resize, and a complete shortcut bar.
- **X11 / VNC desktop**: view Linux GUI apps inside the app with touch, trackpad, keyboard, mouse, and audio.
- **Containers out of the box**: Podman, Docker, and LXC are pre-installed; if podman is empty, Qodroid can fall back to docker automatically.
- **SSH, port forwarding, and USB passthrough**: SSH in from your computer, expose guest ports to the LAN, or pass through USB devices.
- **Sharing and backup**: mount the phone's Download folder inside the VM, export disk images as qcow2, and rebuild Linux from a restore package in one step.
- **Bilingual with offline docs**: built-in user guide, FAQ, and the full GPL v2 text, readable without a network connection.
- **No root**: works on arm64 devices running Android 8+, with no bootloader unlock or custom recovery.

> **⚠️ The built-in Alpine Linux is no longer bundled in the APK as of 2.0.3** (the payload was ~275MB; removing it shrank the APK from ~327MB to ~47MB). On 2.0.3+ you must import Qodroid's own Alpine restore package before using **Built-in Alpine**:
>
> 1. Stop the VM.
> 2. Download **[qodroid-linux-restore-qodroid-20261130-brandfix.tar.gz](https://github.com/mf9593/Qodroid/releases/download/v2.0.2/qodroid-linux-restore-qodroid-20261130-brandfix.tar.gz)** from the [v2.0.2 release](https://github.com/mf9593/Qodroid/releases/tag/v2.0.2) (~291 MB).
> 3. Open the bottom **Disks** tab → **Linux system** at the bottom → **Restore Linux system**, pick that `.tar.gz`, and wait for "Linux system imported".
> 4. On **Home**, choose **Linux → Built-in Alpine**, then start the VM.
>
> The package must contain `vmlinuz-virt`, `initrd.img`, and `alpine-rootfs.squashfs` (matched by basename; subdirectories are fine). Alpine's official `alpine-uboot-*.tar.gz` / `alpine-netboot-*.tar.gz` are not Qodroid restore packages and will fail with missing files. For other distributions or bootable disk images, use **Linux → Imported image (UEFI)** with a qcow2/raw/img disk. The default root password for the built-in Alpine is `qodroid`.

<details>
<summary><b>What's new in Qodroid 2.0.3</b></summary>

- **memfd direct display**: QEMU streams raw pixels straight to the app (dirty-rectangle sending + input over VNC 5901 + push a full frame on reconnect; first-frame latency down from 1300–1900ms to 2–12ms).
- **AAudio audio backend**: low-latency playback-only audio (`-audiodev aaudio`), selectable sound-card model.
- **9p PAC-free setjmp shim**: fixes the 9p downloads-share SIGILL crash on arm64.
- **CPU allowlist clarified**: henge keeps `cortex-a53 / a57 / a76`. a76 is the fastest and is used for Windows / headless Alpine; imported Linux with an Xorg desktop still needs a53 (a76 hits a glamor SIGILL). `auto` already picks per boot mode.
- **Home version + architecture display fixed**: shows the QEMU version and arch matching the current ABI.
- **X11 virtual-key haptics** + other stability fixes.

</details>

<details>
<summary><b>What's new in Qodroid 2.0.2</b></summary>

- **Disk library**: register qcow2 / ISO, copy into internal storage as raw, export qcow2.
- **CPU auto model**: picks the CPU by boot mode (Linux direct / imported image / Windows).
- **henge Windows boot fixes** + 720p firmware + AAudio sound card + Windows DNS fix.
- **About page**: download entry + changelog.
- **The last release with built-in Alpine Linux** (the Alpine payload was removed from the APK afterwards in favor of external import).

</details>

<details>
<summary><b>What's new in Qodroid 2.0.1</b></summary>

- **QEMU hardware settings page (new)**: CPU model, machine type, disk interface and cache, NIC model, display device, USB controller, TCG threading / TB cache / big-core pinning, highmem and custom arguments — all configurable in-app; the CPU / NIC / USB pickers list every model QEMU supports.
- **Selectable display device**: a picker like the NIC's — x86_64: `auto / std / cirrus / vmware / qxl / virtio-vga / none`; arm64: `auto / ramfb / virtio-gpu / ramfb+virtio-gpu / none`; values left over from the other architecture fall back to `auto`.
- **x86 virtio-vga support**: bundles the VGA BIOS ROMs for `virtio-vga / ramfb / qxl / cirrus / vmware` (these models previously failed to boot).
- **Linux image import (UEFI)**: the Linux mode can now import qcow2 / raw / img disk images, attach an install ISO and boot via UEFI (arm64 → AAVMF / x86_64 → OVMF) with a disk / ISO boot-order toggle; the Alpine direct-kernel boot stays.
- **X11 / VNC viewer**: display ratio is now AUTO (full-width top, no distortion) or FILL (full-screen cover, cropped); fullscreen floating menu (graceful QMP shutdown / reboot, three-state extra keys, rotation lock from three entry points); snapshot (savevm) menu moved to the X11 page; RTC now follows host time.
- **Alpine restore package**: root password unified to `qodroid` (was `podroid`); fixed the ttyAMA0 terminal showing nothing (missing getty line in inittab).
- **Misc**: new "clear the QEMU log on every start" setting (on by default); container backup simplified to qcow2 disk-image export + restore-package import; file page and the leftover container counter removed from Home.

</details>

<details>
<summary><b>What's new in Qodroid 2.0.0 compared with upstream</b></summary>

- **Windows VM support**: load x86 disk images directly, with q35 + OVMF/UEFI and a built-in VNC desktop viewer.
- **Windows boot optimizations**:
  - USB absolute pointing is enabled by default (`-usb -device usb-tablet`), so the cursor no longer drifts on touchscreens;
  - a VNC "expose to LAN" toggle was added; by default VNC listens only on `127.0.0.1`, and enabling the toggle lets other devices on the LAN connect;
  - the "auto-login Linux" option is hidden in Windows mode;
  - if Windows has no network access, set its adapter DNS manually to `8.8.8.8` / `223.5.5.5` (QEMU slirp's built-in DNS forwarding is unreliable on Android; `ping` fails because slirp does not forward ICMP, not because the network is down).
- **Container engine fallback**: automatically use docker when podman is empty (useful with 1Panel and similar tools whose containers live in docker); container backup supports both docker and podman and no longer depends on legacy guest scripts.
- **X11 / VNC viewer improvements**:
  - the bottom shortcut bar is aligned with the terminal, with `DEL` / `ENTER` / `SHIFT` / `PASTE` added;
  - a new `WIN` key sends the Win key and opens the Start menu with a single tap;
  - the default touch mode is now Trackpad, and the settings panel selects it by default.
- **Removed disk image backup**: backup / restore now uses container backup only, with no VM disk image export.
- **About page**: a new "Open source & licenses" section includes the full GPL v2 text and works offline.
- **Built-in docs**: the About page links to a user guide covering startup, containers, port forwarding, backups, and common questions.
- **Misc**: the gray hint on the Files page is centered; the changelog has its own page; the image-source dropdown shows the current value.

</details>

## Quick start

1. Download the latest APK from [Releases](https://github.com/mf9593/Qodroid/releases/latest).
2. Install and open Qodroid; on first install, allow installation from unknown sources.
3. Choose **Linux** or **Windows**, then tap **Start VM**.
4. Wait for the status to become **Ready**, then open the terminal.

> **Default credentials**: Linux user `root`, password `qodroid`, SSH port `9922`. After changing the password, use the new one for the terminal and SSH.

```sh
# Containers work right away
podman run --rm alpine echo "hello from a container"
docker run -d -p 8080:80 nginx

# Port forwarding: TCP / UDP, on both QEMU and AVF backends
podroid-forward add 8080 8080 tcp
podroid-forward clean                # remove all port-forwarding rules

# SSH in from your computer
ssh root@<phone-ip> -p 9922
```

## Windows VM

- Boot your own x86 disk image with q35 + OVMF/UEFI firmware.
- USB absolute pointing is enabled by default, so the cursor no longer drifts on touchscreens.
- The desktop is shown in the built-in VNC viewer; VNC listens only on localhost by default, and can be exposed to the LAN when needed.
- The bottom shortcut bar includes `DEL` / `ENTER` / `WIN` / `F1`–`F12`.
- If Windows has no network access, set the adapter DNS manually to `8.8.8.8` / `223.5.5.5`.

> `ping` failing is normal: QEMU slirp does not forward ICMP. Open a web page to check connectivity instead.

## Build

Requires Docker, JDK, and the Android SDK / NDK.

```sh
git clone https://github.com/mf9593/Qodroid.git
cd Qodroid

./build-all.sh all     # kernel, rootfs, QEMU, and APK
./build-all.sh test    # run tests
```

See [CONTRIBUTING.md](CONTRIBUTING.md) for per-component builds and toolchain details.

## Project layout

| Directory | Purpose |
| --- | --- |
| `app/` | Android app: Compose UI, VM control, and settings |
| `terminal-emulator/` | Terminal emulator engine |
| `terminal-view/` | Terminal view component |
| `build-rootfs/` | Alpine rootfs build scripts |
| `build-tools/` | Build helper tools |
| `docs/`, `img/` | Documentation and screenshots |

## Docs and support

- In the app: **About → User guide** (bilingual and readable offline)
- Online: [Documentation](https://mf9593.github.io/Qodroid/docs/guide/)
- Local experimental feature: [Experimental GPU 3D (Neptune) notes](docs/GPU3D.md) (Chinese; includes self-build/install steps and upstream GitHub links)
- Bug reports: [GitHub Issues](https://github.com/mf9593/Qodroid/issues)

## Contributing

Contributions of every size are welcome: bug reports, kernel-config tweaks, new themes, UI polish, X11 input fixes, and more.

- **Pull requests**: read [CONTRIBUTING.md](CONTRIBUTING.md) first, keep changes scoped, run `./build-all.sh test` before pushing, and explain *why* in the PR description.
- **Bug reports**: include your device model, Android version, a short repro, and the diagnostic log (**Settings → Export Diagnostic Log** in the app).

## Credits

| Project | Used for |
| --- | --- |
| [QEMU](https://www.qemu.org) | Machine emulation |
| [Termux](https://github.com/termux/termux-app) | Terminal emulator engine |
| [Alpine Linux](https://alpinelinux.org) | Guest distribution |

Full list in [CREDITS.md](CREDITS.md).

## License

[GPL v2](LICENSE). Qodroid is based on [ExTV/Podroid](https://github.com/ExTV/Podroid); copyright belongs to the original authors and contributors. If this project is useful to you, a Star helps other people find it.

---

<p align="center">
  <a href="README.md">简体中文</a> · <b>English</b>
</p>
