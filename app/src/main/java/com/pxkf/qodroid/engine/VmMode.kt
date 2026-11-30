package com.pxkf.qodroid.engine

/**
 * Boot profile for the QEMU backend. The app can launch either the built-in
 * Alpine Linux system (kernel + initramfs + squashfs, the classic Podroid
 * experience) or a user-supplied disk/ISO image selected from Downloads
 * (Windows on x86_64, a Linux distro, whatever the image contains).
 *
 * Only affects QemuEngine: the AVF backend always boots the built-in Linux
 * payload (it needs a pKVM-compatible guest).
 */
enum class VmMode {
    /** Built-in Alpine Linux: -kernel vmlinuz-virt -initrd initrd.img + squashfs. */
    LINUX,

    /**
     * User-selected image: qcow2/raw disk (UEFI boot) or ISO (CD-ROM install).
     *
     * Always an **x86_64** guest, so this runs the separate
     * `libqemu-system-x86_64.so` binary on the q35 machine with the x86 UEFI
     * firmware (OVMF) — not the arm64 emulator on `virt`. That isn't a detail:
     * the arm64 build only has `aarch64-softmmu` compiled in and cannot even
     * parse `-M q35`.
     *
     * Costs a lot: a second ~30 MB binary in the APK, and TCG-emulated x86_64 is
     * markedly slower than emulated aarch64. It exists because the guests people
     * actually want (Windows, most distros) only ship x86_64 builds.
     */
    WINDOWS,
}

/**
 * Which payload a LINUX-mode boot uses. This is orthogonal to [VmMode]: it
 * picks between the built-in Alpine system and a user-imported disk image,
 * both of which boot through the LINUX mode's arm64/x86_64 engine path chosen
 * by [VmArch].
 */
enum class LinuxBootMode {
    /**
     * Built-in Alpine: -kernel vmlinuz-virt -initrd initrd.img + squashfs rootfs.
     * Requires the Linux assets to be imported (Settings → Import Linux system).
     */
    ALPINE,

    /**
     * User-imported disk image booted via UEFI (AAVMF on arm64, OVMF on x86_64),
     * with an optional ISO attached as a CD-ROM for installing a distro. The
     * guest architecture follows [VmArch], mirroring how WINDOWS mode picks its
     * firmware.
     */
    UEFI_DISK,
}
