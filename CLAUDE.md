# CLAUDE.md

Guidance for Claude Code (and any AI assistant or new contributor) working in this repository. This is the deep map: read it before touching anything. Keep it accurate when you change the code.

## What Is This

Podroid is an Android app that runs a real **Alpine 3.24** Linux VM on stock Android 8+ (arm64) to provide rootless **Podman / Docker / LXC** containers and an in-app **X11 desktop** - no root, no custom recovery.

- **Two interchangeable VM backends** behind one interface (`VmEngine`):
  - **QEMU (TCG)** - software emulation, the default, needs no special permission.
  - **AVF (pKVM)** - hardware-accelerated via the Android Virtualization Framework on Pixel-class devices, after a one-time `pm grant`.
- The guest is a standard Alpine root with **OpenRC as PID 1**. System services live in `/etc/init.d/podroid-*` on a read-only squashfs; a persistent ext4 overlay captures user changes (`apk add`, `rc-update add`).
- An embedded **Termux-based terminal**, an **X11/VNC viewer** (Xvnc + PulseAudio), and a **guest-to-Android bridge** (`podroid-notify` / `podroid-forward`) round it out.

## Key Facts

| | |
|---|---|
| Package | `com.pxkf.qodroid` (debug: `com.pxkf.qodroid`) |
| Version | `versionName` / `versionCode` in `app/build.gradle.kts` |
| Min / target SDK | 26 (Android 8) / 36 |
| Architecture | arm64 (`aarch64`) only |
| Guest | Alpine 3.24 squashfs + persistent ext4 overlay, OpenRC PID 1 |
| Kernel | custom Linux, version pinned by `podroidKernelVersion` in `gradle.properties` |
| QEMU | version pinned by `podroidQemuVersion` in `gradle.properties` |
| UI | Jetpack Compose + Material 3, single Activity |
| DI | Hilt (constructor injection) |
| Async | Coroutines + StateFlow |
| Persistence | Jetpack DataStore (no database; Room is declared but unused) |
| Terminal | vendored Termux fork as local Gradle modules (`terminal-view`, `terminal-emulator`) |
| Languages | English + 中文 (Chinese); see `data/repository/LanguageManager.kt` + `res/values-zh/` |

## Build Commands

All native/VM components are coordinated by `build-all.sh` (Docker-cached):

```bash
./build-all.sh kernel      # custom kernel only (podroid_kernel.config)
./build-all.sh initramfs   # kernel + minimal initramfs
./build-all.sh rootfs      # Alpine squashfs -> app/src/main/assets/alpine-rootfs.squashfs
./build-all.sh qemu        # QEMU + native helpers via Docker (slow first time)
./build-all.sh apk         # Android APK via Gradle
./build-all.sh all         # everything
./build-all.sh deploy      # APK + install in place (adb install -r)
./build-all.sh test        # boot validation: installs, polls console.log for "Ready!"
```

**APK only:** `./gradlew assembleDebug` / `./gradlew installDebug`.

**Unit tests:** `./gradlew :app:testDebugUnitTest` (use the `:app:` form, not the bare task).

**Monitor VM boot:**
```bash
adb logcat -s PodroidQemu
adb shell run-as com.pxkf.qodroid cat files/console.log   # debug build
```

**Release builds** are signed via `signingConfigs.release` (keystore `podroid-release.jks`), fed by the `PODROID_RELEASE_STORE_FILE` / `_PASSWORD` / `_KEY_ALIAS` / `_KEY_PASSWORD` Gradle properties. Release and debug use the same `applicationId = com.pxkf.qodroid` (the `.debug` suffix was removed); version strings carry no `-debug` suffix either.

Native binaries require **16KB page alignment** (`-Wl,-z,max-page-size=16384`) - mandatory on Android 13+; verified by an ELF parser in `build-all.sh`.

## Architecture

### Engine abstraction (the most important thing to understand)

Everything VM-related goes through `engine/VmEngine.kt`, a single interface implemented by two backends and one router:

- **`QemuEngine.kt`** - QEMU/TCG. Software emulation, SLIRP user-mode networking, control via QMP and virtio-console Unix sockets. No special permission.
- **`engine/avf/AvfEngine.kt`** - AVF/pKVM. Uses the Android Virtualization Framework (reached by reflection in `AvfReflect.kt`); networking and control ride **vsock**. Hardware-accelerated; needs `MANAGE_VIRTUAL_MACHINE` + `USE_CUSTOM_VIRTUAL_MACHINE` granted via `pm grant`.
- **`EngineHolder.kt`** - the single Hilt binding for `VmEngine`. Picks the concrete engine at startup based on `EngineSelection` (Auto / AVF / QEMU), watches Settings for backend changes, and routes imperative calls + flow access to whichever is current. Also owns the live diff that applies `PortForwardRepository` changes to the running VM.

When you touch VM behavior, decide whether it is backend-neutral (put it behind `VmEngine` / `EngineHolder`) or backend-specific (inside `QemuEngine` or `AvfEngine`).

### Data flow

```
Terminal UI (Compose)
    | TerminalSession (vendored Termux JNI)
libpodroid-bridge.so  <->  terminal.sock + ctrl.sock  <->  VM  <->  hvc0 + hvc1
boot monitor          <->  serial.sock (QEMU) / console stream (AVF)  ->  console.log + boot-stage detector
QmpClient             <->  qmp.sock (QEMU only)        -> runtime port forwards (netdev_add/remove)
HostRequestServer     <->  host.sock/hvc2 (QEMU) | vsock:9101 (AVF)    <- podroid-notify / podroid-forward
```

QEMU exposes these Unix sockets under `context.filesDir`, each with one role:

- **`terminal.sock`** ↔ virtio-console `/dev/hvc0` - primary terminal I/O. getty runs on hvc0; `libpodroid-bridge.so` relays it to a Termux PTY.
- **`ctrl.sock`** ↔ virtio-console `/dev/hvc1` - resize channel. The bridge debounces SIGWINCH bursts and writes one `RESIZE rows cols\n`; a guest resize daemon `stty`s hvc0.
- **`serial.sock`** ↔ PL011 `/dev/ttyAMA0` - boot-log sink only. The boot monitor streams kernel + init output into `console.log` and the boot-stage detector.
- **`qmp.sock`** - QEMU Machine Protocol for runtime port forwarding and USB hot-plug.
- **`host.sock`** ↔ virtio-console `/dev/hvc2` - the guest→Android host bridge (see below).

On **AVF** there is no QMP and no PL011: the console is captured via `ConsoleFanout.kt`, control/resize go over `VsockControlChannel.kt`, port forwards over `VsockPortForwarder.kt`, and the host bridge over vsock port 9101.

### Boot pipeline

1. The engine launches the VM and starts the boot monitor (`QemuBootMonitor.kt` for QEMU; the console stream for AVF). `BootStageDetector.kt` scans the rolling console buffer (last ~1KB, not per-`read()` chunk - fast devices split markers like `Ready!` across reads).
2. **`init-podroid`** (initramfs, ~45 lines): mounts the persistent ext4 (`/dev/vda` → upper) and the read-only squashfs (`/dev/vdb` → lower), stacks an overlayfs, moves the mounts into the new root, and `switch_root`s into `/sbin/init` (busybox).
3. Busybox `/sbin/init` reads `/etc/inittab` and starts **OpenRC** (runlevels are pre-symlinked at build time - chroot-into-aarch64 doesn't work on an x86_64 builder).
4. OpenRC services on the squashfs do all system bringup:
   - `podroid-bootstrap` - kernel modules, cgroup v2, devpts/shm/mqueue, sysctl, ZRAM swap, `mount --make-rshared /`, container dirs.
   - `podroid-network` - eth0 up, addressing, default route, `/etc/resolv.conf`.
   - `podroid-resize` - reads `RESIZE rows cols` from `/dev/hvc1`, `stty`s `/dev/hvc0`.
   - `podroid-hostd` - the host-bridge daemon (both backends).
   - `podroid-vsock` - the AVF control/forward agent (AVF boots only).
   - `dropbear` - SSH, when enabled.
   - `podroid-ready` - emits `Starting SSH...` / `Almost ready...` / `Ready!`, the markers `BootStageDetector` matches; `Ready!` flips state to `Running` and auto-starts the terminal bridge.

**Why `switch_root`, not `chroot`:** an earlier version `chroot`ed into the overlay, which broke `podman exec -it` - `setns(MNT)` in `crun exec` resets `fs->root`, so the exec'd process saw raw kernel paths (`/mnt/overlay/proc`) instead of `/proc`. `switch_root` reorganizes the kernel mount tree itself, so namespace forks see a clean `/`.

### Guest → Android host bridge

Lets guest processes call back to Android. Guest side: `podroid-hostd` (multi-call C binary, `build-rootfs/host-bridge/podroid-hostd.c`) owns a guest-local `AF_UNIX` socket `/run/podroid-host.sock`; `argv[0]` dispatch also exposes it as `podroid-notify` and `podroid-forward` (symlinks). The daemon relays one request line / one response line to Android over a backend transport: `/dev/hvc2` on QEMU, `AF_VSOCK:9101` on AVF (chosen by the `podroid.backend=avf` cmdline marker). Android side: `engine/hostbridge/` - `HostRequestServer` reads requests over a `HostTransport` (`QemuHostTransport` via `LocalSocket` to `host.sock`, or `AvfHostTransport` via `connectVsock`), `HostRequestDispatcher` parses them, and routes to `NotificationPoster` (posts via `NotificationManagerCompat`) or `PortForwardRepository` (rules persist and `EngineHolder` applies them live). `PodroidService` starts/stops the server over the VM lifecycle. Stop or parent cancellation shuts down the active transport to unblock reads; a transport returned by a late native connect is closed without dispatching. Android accepts only complete UTF-8 request lines up to 8191 bytes (matching the guest buffer). Free-text fields are base64 (`HostProtocol.kt`) so UTF-8 survives. The daemon also self-originates a `STATS containers=<n>` push (inotify-driven, debounced) whenever the podman container count changes, which `HostRequestDispatcher` persists to the `last_container_count` DataStore key for `HomeViewModel` to show live on Home - the same channel on both backends, no polling.

> **Gotcha:** `/dev/hvc2` is a virtio-console **TTY** that defaults to echo on. The daemon must `cfmakeraw()` it, or the TTY echoes Android's responses back and the protocol desyncs after the first request. AVF (a raw vsock socket) is unaffected.

### Downloads sharing over 9p (`engine/avf/AvfDownloadsShare.kt` + `engine/avf/ninep/`)

**AVF only.** Serves the real Android Downloads directory into the guest by running an in-process **9p2000.L** server (`Ninep2000LServer.kt`, ~886 LoC; wire format in `NinepCodec.kt`) over vsock. This is why the guest can read and write user files without the app holding broad storage permissions, and it is how `podroid-backup` archives land in `Downloads/Podroid/backups` for `ContainerBackupRepository` to list.

There is no QEMU equivalent, so any feature built on the share is backend-asymmetric by construction and must degrade cleanly on QEMU.

### USB passthrough (`engine/usb/UsbPassthroughManager.kt`)

QEMU backend only. An unprivileged app can't open `/dev/bus/usb`, so it takes the already-open fd from `UsbManager`/`UsbDeviceConnection` and streams it to QEMU over `qmp.sock` as SCM_RIGHTS (`add-fd`), then hot-plugs with `device_add usb-host,hostdevice=/dev/fdset/N`. A code-registered `BroadcastReceiver` (no manifest `device_filter.xml`) is live only while the VM is `Running`. Gated by the `usb_passthrough_enabled` setting, which also makes `buildCommand()` emit `-device qemu-xhci`. Needs a libusb-enabled QEMU build.

### X11 viewer (`x11/` + `ui/screens/x11/`)

In-app viewer that talks RFB to `Xvnc` in the guest, with touch→mouse, soft-keyboard, external mouse/keyboard, fullscreen, rotation lock, resolution presets, and PCM audio over PulseAudio loopback. Backed by always-on implicit VNC/audio port forwards.

### Internationalization

`data/repository/LanguageManager.kt` + `res/values/` / `res/values-zh/`. `MainActivity.attachBaseContext` wraps the context for the saved locale (read synchronously from a cache file before Hilt is available); changing the language in Settings persists it and recreates the Activity. Don't reintroduce hardcoded user-facing strings - use `stringResource` and keep `values` / `values-zh` in sync.

### Theming

`ui/theme/Color.kt` + `Theme.kt`. All UI color lives in Compose (`res/values*/colors.xml` holds only the launch-window backgrounds). The accent hue is selectable via `PodroidAccentPalettes` — green (`DEFAULT_ACCENT_PALETTE_ID`) is the original identity and the default. A palette swaps ONLY the accent roles (primary/secondary = `accent`, tertiary = `tertiary`); surfaces/text/borders/backgrounds stay the fixed "server console" identity, so every palette reads as the same app in a different accent.

Flow: `SettingsRepository.colorScheme` (DataStore key `color_scheme`, default `"green"`) → `NavGraphViewModel.colorScheme` → `MainActivity` collects it → `PodroidTheme(accentId = …)`, which resolves via `accentPaletteFor(id)`. Like dynamic color (not language), it is consumed entirely inside Compose, so switching **recomposes instantly with no `recreate()` and no cache file**.

Gotchas:
- **Palette `id` values are a persisted contract** — they are stored verbatim in DataStore. Never rename one (a rename silently reverts users to green). Add new palettes to the `PodroidAccentPalettes` list + a `colorScheme_<id>` display-name string (EN + zh) + a case in `SettingsScreen.accentPaletteDisplayName`.
- **Dynamic color overrides the palette.** When Settings → Dynamic color is on (Android 12+), Material You wins and the chosen palette is ignored; the Appearance section says so inline.
- `PodroidTokens.Accent/AccentInk/Amber/Red` are FIXED aliases (not palette-aware). They are used only for semantic status colors (running/starting/error dot + destructive-button border), which stay green/amber/red across every palette by design. Don't route palette-aware color through them.
- Palette picking uses an in-screen `ModalBottomSheet` (needs `@OptIn(ExperimentalMaterial3Api::class)`); it applies via Compose state, so it adds no nav callback and does NOT trip the SettingsScreen dual-instantiation trap.

### Navigation

Single-activity Compose app: `ui/navigation/NavGraph.kt` routes `setup → home → terminal / settings / x11`. `TerminalViewModel` is scoped outside the `NavHost` so the session survives screen changes. The setup wizard shows until setup is marked complete in DataStore.

**Dual-instantiated screens (recurring bug):** some screens are rendered from TWO call sites, and their navigation callbacks are constructor params defaulting to `{}`. `SettingsScreen` is the main one: the standalone `Routes.SETTINGS` destination in `NavGraph.kt` AND the Settings **pager tab** (`HomePagerHost.kt`, `PAGE_SETTINGS`). Wire a new callback in only one site and the other silently compiles and shows a tappable row that does nothing (the default `{}`). This has bitten the More→About/Status rows and earlier Settings rows. **Whenever you touch a prop/nav-callback on a screen used both as a nav destination and as a pager tab, update BOTH `NavGraph.kt` and `HomePagerHost.kt`.** (Other pager tabs — Home/Disk/Terminal content — are only ever embedded with `embedded = true`, so they don't have this trap.)

## Project Structure

```
/
├── app/                              # Android module
│   └── src/main/
│       ├── java/com/excp/podroid/
│       │   ├── MainActivity.kt           # single Activity, locale wrap, WindowSizeClass
│       │   ├── PodroidApplication.kt     # Hilt app, asset extraction on first run
│       │   ├── engine/
│       │   │   ├── VmEngine.kt           # backend interface
│       │   │   ├── EngineHolder.kt       # Hilt binding; routes to current engine; port-forward diff
│       │   │   ├── EngineModule.kt, EngineSelection.kt
│       │   │   ├── QemuEngine.kt         # QEMU/TCG backend, buildCommand()
│       │   │   ├── QemuBootMonitor.kt, BootStageDetector.kt
│       │   │   ├── QmpClient.kt          # QMP: port forwards + USB add-fd
│       │   │   ├── ResizeNotifyingSession.kt, VmState.kt
│       │   │   ├── avf/                  # AVF/pKVM backend (engine, reflection, vsock, console)
│       │   │   │   ├── AvfDownloadsShare.kt  # live Downloads share, AVF only (see below)
│       │   │   │   ├── AvfDiagnostics.kt     # AVF diagnostic + smoke-test entry point
│       │   │   │   └── ninep/                # in-process 9p2000.L server (Ninep2000LServer, NinepCodec)
│       │   │   ├── hostbridge/           # guest->Android bridge (transport, server, dispatcher, notify)
│       │   │   │   └── HeadlessModeManager.kt # single source of truth for server (headless) mode
│       │   │   ├── control/              # ControlProvider: shell-only `adb shell content call` test interface
│       │   │   └── usb/                  # UsbPassthroughManager
│       │   ├── service/PodroidService.kt # foreground service; owns VM lifecycle, wakelock, notification; also VmControlReceiver (boot autostart + START_VM/STOP_VM automation intents)
│       │   ├── data/repository/          # Settings, PortForward, Update, Language, ContainerBackup (all DataStore)
│       │   ├── di/                       # Hilt module
│       │   ├── util/                     # NetworkUtils, ShellQuote, HostMetrics + VmLoadSampler + PerformanceDiagnostics (Status screen), CpuTemperatureReader, DeviceResourcePolicy (load-balance sizing)
│       │   ├── x11/                      # X11/VNC viewer engine
│       │   └── ui/                       # Compose: navigation, theme, screens/{setup,home,terminal,settings,x11,status,backup}, components
│       ├── res/values, res/values-zh/    # strings (EN + Chinese)
│       ├── assets/                       # vmlinuz-virt, initrd.img, alpine-rootfs.squashfs (all gitignored, built locally),
│       │                                 # qemu/, colors/ (122), fonts/ (13), ui-fonts/
│       └── jniLibs/arm64-v8a/            # native executables (see below)
├── terminal-view/, terminal-emulator/   # vendored Termux fork (local Gradle modules)
├── init-podroid                         # initramfs bootstrap: overlay + switch_root
├── podroid-bridge.c                     # PTY <-> virtio-console relay -> libpodroid-bridge.so
├── podroid-launcher.c                   # exec wrapper that ties QEMU's lifetime to the app -> libpodroid-launcher.so
├── Dockerfile                           # kernel + initramfs + QEMU build
├── build-tools/                         # static assets used during Docker builds
│   └── cross-android-aarch64.ini        # Meson cross-compilation config for aarch64-android26
├── build-rootfs/
│   ├── Dockerfile.rootfs, build-rootfs.sh
│   ├── vsock-agent/                     # podroid-vsock-agent.c (AVF control/forward agent)
│   ├── host-bridge/                     # podroid-hostd.c (guest->Android bridge daemon + CLIs)
│   └── files/etc/                       # OpenRC services + configs baked into the squashfs
├── build-all.sh, gradle.properties, build.gradle.kts, settings.gradle.kts
└── README.md, CONTRIBUTING.md, CREDITS.md
```

## Native Binaries (`app/src/main/jniLibs/arm64-v8a/`)

ELF executables renamed `.so` for APK packaging; run via `ProcessBuilder` / `TerminalSession`, not loaded as JNI libraries. All 16KB-aligned.

| File | What it is |
|---|---|
| `libqemu-system-aarch64.so` | QEMU TCG emulator |
| `libpodroid-bridge.so` | PTY ↔ virtio-console relay (from `podroid-bridge.c`) |
| `libpodroid-launcher.so` | exec wrapper for QEMU process lifetime (from `podroid-launcher.c`) |
| `libslirp.so` | SLIRP user-mode networking (soname patched `.so.0`→`.so`) |

The terminal emulator JNI is built from the vendored `terminal-emulator` module (rebuilt for 16KB pages), not shipped as a prebuilt here.

## QEMU command construction (`QemuEngine.buildCommand()`)

- `-serial unix:serial.sock` (boot log) + a `virtio-serial-pci` bus carrying three virtconsoles: `terminal.sock` (hvc0), `ctrl.sock` (hvc1), `host.sock` (hvc2, the host bridge - **order matters**, the guest expects host bridge on hvc2).
- `-qmp unix:qmp.sock` for runtime port forwards + USB.
- RAM, CPU count, and user-editable extras (`-cpu`, `-accel`, RNG, etc.) from `SettingsRepository`.
- Two virtio block devices: `/dev/vda` ← `storage.img` (writable ext4 overlay upper, resized on first boot), `/dev/vdb` ← `alpine-rootfs.squashfs` (read-only zstd lower).
- SLIRP networking; `-device qemu-xhci` when USB passthrough is enabled.

## Build pipelines

- **`Dockerfile`** - custom Linux kernel (arm64 defconfig + `podroid_kernel.config` modules + `forced_builtin.config` forcing overlayfs / netfilter / bridge / veth / tun / FUSE / IPv6 etc. to `=y`) and QEMU cross-compiled against the NDK. A build-time check greps the resolved `.config` and **fails the build** if any critical option isn't `=y` (guards against silent Kconfig demotion from unmet tristate deps). QEMU needs `--enable-libusb` (for passthrough) and a few Android/Bionic patches; `build-all.sh qemu` may need `docker build --network=host`.
- **`build-rootfs/Dockerfile.rootfs`** - fetches the Alpine minirootfs, runs `build-rootfs.sh` (apk-installs alpine-base + openrc + podman + crun + fuse-overlayfs + docker + lxc + dropbear + iptables/nftables + bridge-utils, sets root password `qodroid` (SSH: `ssh root@<host> -p 9922`, the guest's 22 forwarded to host 9922; password is the documented default and safe to share — this is the throwaway built-in Alpine, not the user's data), seals file caps on `newuidmap`/`newgidmap`, copies the OpenRC services and the cross-compiled `podroid-vsock-agent` + `podroid-hostd`, wires runlevels via direct symlinks), then `mksquashfs -comp zstd` (kernel ships `CONFIG_SQUASHFS_ZSTD=y`).

## Performance tuning (TCG path; KVM is impossible without root)

In `QemuEngine.buildCommand()`: `tcg,thread=multi`, larger `tb-size` for ≥2GB RAM, dedicated `iothread` on `virtio-blk-pci`, `-cpu max,pauth-impdef=on`. More vCPUs are not better here: on an 8-core phone, 8 measured slower than 4 on every metric. Guest cmdline: `mitigations=off` (safe inside TCG), per-device `mq-deadline`. `init-podroid`/bootstrap: ZRAM lz4 swap at 1.5x RAM (lz4 averages about 3x, so the backing store stays well under RAM). `CONFIG_EXT4_FS_SECURITY=y` + `CONFIG_SQUASHFS_XATTR=y` keep `security.capability` xattrs across the overlay (rootless podman's `newuidmap` needs them). What won't work without root: `io_uring` (seccomp), CPU affinity, KSM, TAP networking, host hugepages.

### GPU acceleration is out of reach rootless (why "just use virgl / virtio-gpu-gl" doesn't work)

Three distinct loads are easy to conflate; only the last (and lightest) can touch the phone GPU:

| Stage | What runs it | Offloadable to the phone GPU? |
|---|---|---|
| ① In-guest rendering (DWM compositing, Chrome rasterization) | guest vCPU (software) | ❌ only via virgl, blocked (below) |
| ② QEMU display-backend copy/compose (framebuffer → output) | host CPU (the QEMU process) | ❌ blocked (below) |
| ③ App-side present (pixels → screen) | app process | ✅ **already GPU-accelerated** (`X11SurfaceRenderer` hw-present / SurfaceView hardware compose) |

- **rootless** = running as a normal app (`untrusted_app`), no superuser. SELinux + Linux permissions wall off every privileged device node: KVM (`/dev/kvm`), GPU render nodes (`/dev/mali0`, Adreno DRI nodes), raw USB. This is the same wall that blocks KVM.
- **henge** (the ARM64→ARM64 in-process accelerator) speeds up **vCPU instruction execution only** — it makes software rendering *faster* but it is still the CPU painting pixels. It never touches the GPU, so it cannot provide graphics acceleration. It is the strongest CPU acceleration available rootless (KVM would need `/dev/kvm`).
- **virgl / `virtio-gpu-gl`** is the ONLY way to move stage ① off the vCPU, but its host side must open a GPU render node, which a rootless QEMU process cannot do. Even if it could, command serialization + vring + context switches on a phone's weak iGPU (and Windows' D3D→OpenGL translation, often capped to a low GL version) would likely be *slower* than plain 2D. So don't reach for it.
- **`virtio-gpu-pci` without a guest driver is just `Microsoft Basic Display Adapter`** — same as ramfb, which is why Windows falls back to 800×600 (see the `auto` single-card decision in `QemuEngine.buildCommand()`). Swapping the device name changes nothing without a driver, and the 2D path only covers blit/fill/resource-pass, not window compositing — in a software-rendered desktop the bottleneck is stage ①, so the saving is unmeasurable (the classic "swapped devices on UTM, Chrome still Software only, no difference").
- **The memfd display backend already minimizes stage ②**: QEMU sends dirty *rectangles* (not whole-framebuffer pixel pushes), and the app blits only those. Framebuffer transfer is not the bottleneck.
- **Net**: keep dirty-rect updates and app-side hardware present (both done); reduce in-guest render load (disable animations/transparency, lower resolution). Don't chase GPU offload — it is architecturally blocked rootless, not an app-side fix.

## Quirks & gotchas

- **Nav callbacks on dual-instantiated screens (SettingsScreen).** Settings renders twice — the `NavGraph.kt` `Routes.SETTINGS` destination AND the `HomePagerHost.kt` `PAGE_SETTINGS` tab. Navigation callbacks are params defaulting to `{}`, so wiring a new one in only one site compiles clean but the other site's taps do nothing. When adding/changing a callback, update BOTH call sites. (Details under Architecture → Navigation.)
- **`CONFIG_DEVTMPFS_MOUNT=y` pre-mounts `/dev` before `/init` runs.** `init-podroid` must use `mount ... || true` for the devtmpfs line — the kernel's pre-populated `/dev` is sufficient and a second `mount(2)` returns EBUSY. Also: `size=` is not valid for devtmpfs in kernels where it is ramfs-backed (causes EINVAL). Either failure exits util-linux with `MNT_EX_FAIL=32`; `set -e` propagates `exit(32)`, encoded as `exitcode=0x00002000` ("Attempted to kill init!"). Always keep the `|| true`.
- **util-linux `mount` stops option parsing at the first non-option argument** when `POSIXLY_CORRECT` is set. Put `-o` flags *before* device and mountpoint (`mount -t proc -o noexec,nosuid,nodev proc /proc`), not after. Options placed after the mountpoint are silently dropped, causing `mount(2)` to be called with `flags=0` and returning EPERM — which util-linux prints as "must be superuser to use mount" even for root.
- **`Dockerfile` heredoc gotcha.** Docker BuildKit's parser treats `[section]` lines inside `RUN ... << 'EOF'` heredocs as unknown Dockerfile instructions and aborts the parse. Instead of using shell heredocs in `RUN` for multi-line config files, use `COPY build-tools/<file>` from the build context. The Meson cross-compilation config lives in `build-tools/cross-android-aarch64.ini` for this reason.
- **Backend asymmetry is the #1 source of bugs.** QEMU = SLIRP + QMP + virtio-console (TTY); AVF = DHCP + vsock (raw sockets). Test both. The host bridge's `cfmakeraw` on hvc2 (above) is a concrete example.
- **Boot detection** scans a rolling buffer, not per-read chunks (fast devices split markers).
- **Bridge stderr is silenced** (`dup2(/dev/null, STDERR)`): it runs as a `TerminalSession` subprocess whose stderr IS the PTY. Never add `fprintf(stderr, ...)` to `podroid-bridge.c`.
- **`forceUpdateSizeFromView` must not multiply by scaledDensity** - `TerminalView` passes the raw int textSize to `Paint`; mismatched math renders TUI apps in the wrong grid.
- **SLIRP's ICMP works here** - `ping 8.8.8.8` from the guest gets replies (libslirp proxies echo through an unprivileged ICMP socket, which Android grants app UIDs; the `ttl=255` on replies is SLIRP synthesizing them). A `ping: bad address` is therefore a DNS failure, not an ICMP one. SLIRP's DNS forwarder *is* unreliable on Android: `10.0.2.3` resolves upstream by reading the host's `/etc/resolv.conf`, which Android does not have, so the guest is given up to two distinct device IPv4 resolvers in order plus deduplicated public fallbacks (or the original `10.0.2.3`/public list when no valid device resolver is available).
- **Privileged ports**: the app can't bind host ports < 1024 (no `CAP_NET_BIND_SERVICE`), so SSH is on 9922, not 22. Forward to a high host port.
- **Reflection into the vendored Termux fork** (`mTermSession`, `mEmulator`, `mCurrentDecSetFlags`) is kept by `app/proguard-rules.pro`.
- **Persistence is sacred**: DataStore keys and `filesDir` paths survive every release; renames need migration. Updates must install in place (same `applicationId` + signing key, monotonic `versionCode`).
- **`aio=native` IS compiled in now (libaio statically linked), but it needs `cache=none`.** Both bundled `libqemu-system-*.so` are built from the henge-patched QEMU 11.1.3 tree with `CONFIG_LINUX_AIO=y`: libaio 0.3.113 (Debian pool tarball) built with the NDK into `/tmp/qemu-deps/lib/libaio.a` and linked statically, so there is no `libaio.so` to ship. Because kernel AIO only works on files opened `O_DIRECT`, QEMU aborts `aio=native` with "aio=native was specified, but it requires cache.direct=on" unless the cache mode is `none` (the app's default). `QemuCapabilities.supportsNativeAio()` still streams the binary looking for the no-libaio diagnostic ("aio=native was specified, but is not supported in this build"), and `buildCommand()` degrades a stored `native` to `threads` when the probe fails — defence in depth for an APK that ever ships a libaio-less QEMU again. Never add another `aio=` site without going through the same effective value, and after any QEMU rebuild re-run `QemuCapabilitiesTest` plus one real boot (the loss would otherwise be silent until boot).
- **The two QEMU arches share one version (11.1.3) but need two source trees.** The henge (ARM64→ARM64 in-process accelerator) patch adds engine calls to *common* code (`system/physmem.c`, `ui/ui-hmp-cmds.c`, `hmp-commands.hx`), which is compiled once and linked into every target, so a henge-patched tree cannot link `qemu-system-x86_64` (`undefined symbol: henge_allowed/henge_irq_report/...`). Recipe: `qemu-system-aarch64` builds from the henge tree (`/tmp/qemu-acce-test/src/qemu-henge/work/src`); `qemu-system-x86_64` builds from a copy with the henge hunks reverted to pristine (`accel/henge` deleted, `accel/{Kconfig,meson.build}`, `trace/meson.build`, root `meson.build` `accel/henge` subdir, `hmp-commands.hx`, `include/monitor/hmp.h`, `system/{cpus,physmem,vl}.c`, `ui/ui-hmp-cmds.c`). Both trees keep every Android-only bit, so both arches get sound and the memfd display: `audio/aaudio.c` added unconditionally to `audio_ss`, `ui/memfd.c` to `ui_ss`, `AAUDIO` in `audio/audio.c` + `qapi/audio.json`, PAC-free `util/qemu_jmp.*`, the osdep `st_*_nsec` undef, and the libslirp DNS patch. Two more bionic gaps to shim at configure/build time: no `fallocate(3)` wrapper (`-include fallocate_shim.h` keeps `CONFIG_FALLOCATE` off while the ZERO_RANGE/PUNCH_HOLE paths still compile) and a `<linux/fs.h>` that predates the `RWF_*` write-hint flags libaio's `io_prep_pwritev2` takes. Verify a rebuilt pair with: the "is not supported in this build" literal present only for `io_uring` (not `aio=native`), `QEMU_MEMFD_PORT` and `AAudio_createStreamBuilder` in BOTH binaries, `llvm-readelf -l` first LOAD align `0x4000`, and NEEDED limited to `lib{z,m,epoxy,virglrenderer,aaudio,dl,c}.so`.
- **henge's ceiling is ~50% of host, and the guest CPU model is only an ID.** Measured on SM8850 (8× Oryon, prime cores 6/7) with `sysbench cpu --cpu-max-prime=20000`: Alpine guest 4 threads **6.3–6.6k** events/s vs **12.5–13.2k** native (49–52%), 6 threads **9.8k** vs **18.8k** (52%), 8 threads **11.8k** vs **24.0k** (49%), single-thread **1.5–2.0k** vs **3.3–4.4k**. `cortex-a53`, `cortex-a57` and `qcom-oryon` (v8.0 A57 base + Oryon MIDR `0x51/0x002`) land within 1–2% of each other, because henge copies ALU/SIMD/FP instructions but every load/store takes the software-TLB path and branches/sysreg/barrier/PAC go through helpers. Guest CPU model, `bind`, vCPU count and temperature do not move the ratio (temperature explains ~4%, and the `thermal_zone14` reading is erratic anyway). Don't re-run these experiments expecting 80%: that needs engine changes, and `qcom-oryon` is not a speedup. Its base was also tried at ARMv8.2 (`aarch64_a76_initfn` instead of the A57 v8.0 base): the guest then advertises `atomics/fphp/asimdhp/asimddp` and still boots Alpine, but sysbench, `fork`+`exec`, `find` and `gzip` all landed on the same numbers — and the desktop/Windows guests are the ones v8.2 models are documented to break, so the shipped model keeps the v8.0 base.
- **The engine's build is already at its measured optimum; rebuilding won't add 30 points.** `accel/henge/engine/core/machine.c` defaults `HV_TLBT=1` (table-major TLB; its comment records 9–20% measured) and `HV_RECHECK=1`; `HV_GROUPS` is off because it "measured no faster" and makes the emitted code ~15% bigger. The engine compiles `-O2 -g` (meson `buildtype=debug` + `optimization=2`), with no LTO/PGO in the shipped build. ThinLTO was built (`-Db_lto=true -Db_lto_mode=thin`) and A/B'd ABABAB with ~45°C starts: the one pair whose thermal trace matched exactly (44.6→71.5°C) scored 6602 vs 6525 events/s (−1.2%, noise), and the binary grew 7% (39.3 MB vs 36.8 MB), so it is not shipped. PGO would need on-device training for a single-digit ceiling. The only routes to 70–80% are engine work (native FP, ASID-tagged TLB, cross-page direct chaining, a softmmu fast path) or hardware virtualization (KVM/pKVM) — both outside a rootless app's reach.
- **The engine source is public (GPL-2.0 — both `ammaarreshi/WindowsiOS` and `Leviidev/Henge` ship the GPLv2 text) and there is newer JIT work than the vendored copy.** The vendored engine is `ammaarreshi/WindowsiOS` @ `0071d69` (2026-11-11); `Leviidev/Henge` is an actively developed sibling (same arm64→arm64 engine, macOS-on-iOS) whose `core/` has knobs this copy lacks (its `CHANGELOG.md` also documents the measured ones). Backported the newest, `aabd75fa` "hoist a loop's exit_req check into the hot part": it is **already folded into `patches/0001-henge-engine.patch`** with `HV_HOIST_CHECK` defaulting to **0** (set the env var to 1 to A/B it). It builds and boots; sysbench is memory-bound and shows no gain (single 1964→1988 events/s, 4 threads 6576→6009–6420, inside run-to-run/thermal noise), which is why it ships off. Inline `TCR_EL1`/`PAR_EL1` MRS (`c7f42798`) **is shipped** (`7fe3753`: MRS exits −96%, throughput unchanged); inline `PAN` is not (read-heavy workloads −22%). Slow-path TLB reuse (`9066982d`) and `HV_RECHECK` off (`9b17e7e8`) were evaluated and closed. None of them closes the 2× memory/MMU gap; the only structural fix is a fastmem window, for which upstream has only the `HV_KVA_HIST` instrumentation that sizes it.
- **The guest's "CPU name" is SMBIOS type 4, not the MIDR.** On arm64 Windows there is no CPUID brand string: `ProcessorNameString` (and CPU-Z's Name field) is filled from SMBIOS type 4 "Processor Version", which QEMU defaults to the machine type (`virt-11.1`). The MIDR being Qualcomm `0x51/0x002` is invisible to the OS. `QemuEngine.buildCommand` now passes `-smbios type=4,manufacturer=Qualcomm,version=Snapdragon 8 Elite (Oryon)`, so CPU-Z/Device Manager show the real part (verified on CPU-Z ARM64 1.06: Name "Snapdragon 8 Elite (Oryon)", Specification "4x Oryon Gen2 r0p0 @ 2.46 GHz", 4 cores/4 threads, L1 32/48 KB, L2 4×2 MB). It is a firmware string, not a performance change; delete the argument to get QEMU's default back.
- **The AOT translation cache (`HV_AOT_*`) is correct, opt-in, and proven not to be the two-digit lever. Measurement, not assumption.** Same-process replay re-emits a pristine pre-fixup snapshot at a fresh address pair (site stubs rebind to freshly allocated slots), and a persistent append-only log (`HV_AOT_FILE`, records keyed by VA + block flags + guest-content hash) makes it survive a reboot. Correctness: the engine's `HV_AOT_SELFTEST` reports 0 mismatches, and a deterministic 3M/2M-iteration awk checksum is byte-identical with AOT on (156K/260K replays) and off. Hit rates: Alpine warm boot loads 144,406 blocks (77 MB) and gets 646,536 replays in one boot, 100% from file; Windows loads 107,017 blocks and gets ~30K file hits. **The ceiling is the problem, not the mechanism**: `translate_ms` (`HV_AOT_METRICS=1`) is **4–7% of Windows boot wall time** (12–14 s at t=200 s, ~20 s over a ~400 s boot), so a *perfect* cache can save at most 5–6%, and measured savings are lower (~1 s on Alpine, unmeasurable on Windows). The rest is virtio I/O, device model, guest kernel init and host scheduling — none of it JIT. The persistent set is also capped by guest ASLR: `aslr-reject ≈ 1.0M` blocks per Windows boot have their code in the cache but under another VA (Windows does its own KASLR; **`nokaslr` is a Linux-only cmdline parameter and does not apply**), while `skip-va ≈ 30K` are user-mode blocks never stored. Only ~78% of captured blocks are VA-stable (kernel/firmware), and those are worth seconds. Module-bias relocation would reclaim the 1M rejected blocks for an estimated ≤+5–6% of *boot* wall, touches nothing steady-state, and costs 1–2 weeks — deliberately not done. Treat AOT as a frozen experiment: `HV_AOT_MEM` / `HV_AOT_FILE[_WRITE]` / `HV_AOT_SITES` / `HV_AOT_METRICS` all default off, and the AOT-off path is unchanged. **Do not reopen this expecting a two-digit boot win; the three walls are measured and closed** — steady state ~40–45% of native single-core (5.4 words/insn is the design floor, all remaining levers ~10% with high risk), boot translation 4–7% of wall (AOT ceiling 5–6%), and no EL2/guest-side access rootless. Podroid's benchmark is "does a real Windows ARM64 guest run on stock Android", not "how close to native".
- **The engine's own counters point at memory, not branches — and at KPTI.** `HV_STATS=<secs>` makes henge dump its counters to stderr (set it through the `hengeEnv` map to A/B without rebuilding; the stderr drain also keeps the last 40 lines for the log viewer). A 4-thread sysbench run on `qcom-oryon` showed `inline words per insn 5.45` (memory **37% of instructions × 10.0 words**, branch 17%×5.7, branch-reg 3%×11.2), `entries 0.34M/s` with 74% chain fill, **conditional-branch IJC misses 0/s**, TLB misses 29K/s (~0.05% of accesses), and **33.6K address-space switches/s, saving/restoring 106 TLB entries each**, plus 213K/s dead-salt IJC fills. The switches were KPTI: `mitigations=off` does **not** disable it (dmesg: "kernel page table isolation forced ON by KASLR"); only `kpti=off` does. The Alpine cmdline now carries `kpti=off` — switches fall to ~200/s. Measured with and without on the same Alpine/qcom-oryon guest: 3000 `fork`+`exec` take **17s vs 18–19s**, 50 MB `gzip -6` **3s vs 3–4s**, ten `find /usr` **2s vs 3–4s** (sysbench only moved 2–3%, it is nearly syscall-free). The VM is local and single-tenant, so the isolation buys nothing here. Note the `entries` line is a **count** breakdown of dispatcher iterations (`why[]` in `dispatch.c`), not time — directly chained entries never reach the dispatcher and are not in the denominator, so "chain fill 74%" does not mean 74% of time spent re-chaining.
- **`QemuEngine` has an empty `hengeEnv` map made for A/B runs.** `private val hengeEnv: Map<String, String> = emptyMap()` is applied to the QEMU process environment (`pb.environment()[k] = v`), so filling it tests `HV_*` knobs without rebuilding the engine (e.g. `"HV_HOIST_CHECK" to "0"`, `"HV_STATS" to "1"`; engine stats then land in logcat tag `PodroidVM-err`, truncated at 300 chars per read).
- **HyperOS "OneKeyClean" force-stops the app and takes the VM with it.** `dumpsys activity exit-info com.pxkf.qodroid` on 2026-12-12 showed `reason=10 (USER REQUESTED) subreason=21 (FORCE STOP) description=stop com.pxkf.qodroid due to OneKeyClean` (10:43 and 10:53). The guest console had a clean `Ready!` and there was no SIGILL — a benchmark dying with "connection refused" is this, not a crash. For long runs put the app on "no restrictions" and lock it in recents, or the process disappears mid-test.

## VM migration / upgrades (how the guest updates without a reset)

The guest system layer updates across app versions with **no VM reset and no data loss**, on both backends. The machinery:

- **Plain overlay (never re-add metacopy/index/redirect).** `init-podroid` mounts the rootfs overlay as `lowerdir=/mnt/lower,upperdir=/mnt/persist/upper,workdir=/mnt/persist/work` only. Plain overlayfs tolerates a swapped lower, so a new squashfs (re-extracted by `PodroidApplication` on every update) goes live on the next boot while the persistent upper is preserved. **Do not re-add `metacopy=on`/`index=on`/`redirect_dir=on`** - they bind the upper to a specific lower and reintroduce the corruption-on-update bug (the whole reason resets used to be needed).
- **Version anchor.** The squashfs ships `/etc/podroid/system-version` (baked from `versionCode` by `build-all.sh` -> `Dockerfile.rootfs` ARG -> `build-rootfs.sh`). The last-applied version persists at `/mnt/persist/.podroid/applied-version`.
- **One-time legacy normalization.** `init-podroid` runs `podroid-overlay-normalize` (shipped in the squashfs, invoked via `/mnt/lower`, before the overlay is stacked) once per device (guarded by `/mnt/persist/.podroid/normalized`) to strip pre-existing `metacopy`/`redirect`/`index` state from uppers created by the old metacopy overlay. No-op on fresh/normalized uppers.
- **Imperative hooks.** `podroid-migrate` (OpenRC, runs `before podroid-bootstrap`) executes `/etc/podroid/migrations/<v>.sh` for `applied < v <= system-version` in order, then advances `applied-version` atomically. **To ship a fixup in a new release** (e.g. enable a newly-added service): add `build-rootfs/files/etc/podroid/migrations/<versionCode>.sh`, idempotent, install it in `build-rootfs.sh`. Pure file additions/changes need NO script - the overlay union surfaces them.
- **Reliability:** the marker advances only after migration completes (crash -> idempotent re-run); nothing auto-wipes `/mnt/persist`; `init-podroid` keeps its `FATAL -> exec sh` recovery shell.

## Vector drawable / icon generation spec

Custom title-bar icons must look identical to the neighboring Material icons. When adding or editing an icon under `res/drawable/`:

- **Size:** `android:width="24dp"`, `android:height="24dp"`, `viewportWidth="24"`, `viewportHeight="24"` — same as Material action icons.
- **Visual weight:** draw the path to span roughly **2..22** (not a cramped 4..16 box). A path only ~16 units wide inside a 24 viewport renders visibly smaller than adjacent icons. `ic_ethernet_port.xml` is the reference (body spans 2..22 × 3..21).
- **Fill:** use `android:fillColor="#FFFFFFFF"` (white) so Compose tinting works. Set `fillType="evenOdd"` when the shape has holes (e.g. the RJ45 pin slots).
- **Tint — do NOT set one:** render with `Icon(painterResource(...), contentDescription = ...)` and let the default `LocalContentColor` apply. Do not pass `tint = MaterialTheme.colorScheme.onSurfaceVariant` (or any explicit tint) unless intentionally overriding — an explicit tint makes the icon a different color from every other title-bar icon. `HomePagerHost` / `SettingsScreen` both use the untinted form; keep them that way.

## Common tasks

- **Kotlin/UI change** → `./gradlew assembleDebug && ./gradlew installDebug`.
- **OpenRC service / package list / guest CLI change** → edit under `build-rootfs/`, `./build-all.sh rootfs`, rebuild APK. New/changed system files go live on the **next VM boot** with no reset (the plain-overlay union surfaces them; see "VM migration / upgrades"). The exception is a path the user already modified - it lives in the persistent upper and keeps the user's version until removed, so use a `/etc/podroid/migrations/<v>.sh` script for that case.
- **`init-podroid` change** → `./build-all.sh initramfs`, rebuild APK.
- **New boot stage** → emit the marker in the right OpenRC service + match it in `BootStageDetector`.
- **New setting** → add a DataStore key + Flow in `SettingsRepository`, UI in `SettingsScreen`, setter in `SettingsViewModel`, and plumb into `VmConfig`/`buildCommand()` if it affects the VM.
- **New user-facing string** → add to `res/values` AND `res/values-zh`, use `stringResource`.
- **Verify before "done"**: compile, run `:app:testDebugUnitTest`, and for behavior changes install and walk the flow on a device (unit tests don't catch DI/graph or backend-specific issues).

## Proving a change on a device

Unit tests cover pure logic only. Anything touching VM behavior, the engine boundary, or a user-visible flow is unproven until it runs on hardware, and **the two backends need two different devices**:

| Backend | Device requirement | Extra setup |
|---|---|---|
| QEMU | any arm64 Android 8+ device | none; this is the default path |
| AVF | a device reporting `android.software.virtualization_framework` (Pixel-class) | `pm grant` both `MANAGE_VIRTUAL_MACHINE` and `USE_CUSTOM_VIRTUAL_MACHINE`, then force-stop the app |

Check AVF capability before assuming a device can exercise it:

```bash
adb shell pm list features | grep virtualization
```

A device without that feature can *never* run `AvfEngine`, no matter the `EngineSelection` setting. `EngineHolder.pick()` re-evaluates only at process start, so a fresh `pm grant` does not take effect until the app is force-stopped and relaunched.

**A change that touches both backends is unproven until it has been installed and walked on both.** Backend asymmetry is the #1 source of bugs (see Quirks & gotchas), and `AvfEngine.kt` is the most-churned file in the repository, so a QEMU-only test is the easiest way to ship a regression.

### Driving the app from adb

`engine/control/ControlProvider.kt` answers `adb shell content call`, so a device test does not have to tap through the UI. It ships in both build types, because release is where R8 bugs show up. Each call returns one line, `ok ...` or `error ...`.

```bash
C="adb shell content call --uri content://com.pxkf.qodroid.control --method"   # debug: com.pxkf.qodroid.control
$C state                              # vm, backend, selection, boot stage, forwards, versionCode
$C set-backend --arg qemu             # auto | avf | qemu; force-stop and relaunch to re-pick
$C forward-add --arg tcp:8080:80      # goes through PortForwardRepository, so EngineHolder applies it live
$C forward-remove --arg tcp:8080:80
$C backups                            # archive names the app sees
$C navigate --arg container_backup    # home | terminal | settings | status | container_backup | package_manager | qemu_settings
adb shell am broadcast -a com.pxkf.qodroid.action.START_VM -n com.pxkf.qodroid/.service.VmControlReceiver   # and STOP_VM
```

The framework does **not** permission-check `ContentProvider.call()`, so the manifest `android:permission` is only defense in depth. The real gate is `isCallerAllowed()` in `call()`: uid 0, uid 2000 (shell), or a caller holding `DUMP`. Keep that check first in `call()`; without it any installed app could open a LAN-facing port forward. New methods must go through the same repositories the UI uses, never straight to an engine.

Reading the VM console depends on build type: `run-as` works on debug, but **release builds are not `run-as`-able**, so use `su` or **Settings → Diagnostics → Export Log** there.

```bash
adb shell run-as com.pxkf.qodroid cat files/console.log   # debug only
```
