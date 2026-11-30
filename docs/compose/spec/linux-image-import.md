---
feature: linux-image-import
status: in-progress
updated: 2026-11-23
source: main
---

# Linux 模式导入现成镜像（UEFI + 磁盘/ISO）

## Report
[Not finalized yet]

## [S1] Problem
Linux 模式目前只能用内置 Alpine（direct-kernel：kernel+initrd+squashfs），无法导入用户自己的
Linux 系统镜像。Windows 模式已经支持「导入 qcow2/raw 磁盘 + 挂载 ISO + UEFI 启动」，Linux 模式
没有对等能力。用户希望 Linux 也能像 Windows 一样导入现成的 Linux 系统镜像（如 Ubuntu/Debian
arm64/x86_64 镜像），挂 ISO 装系统，用 UEFI 启动。

## [S2] Design

### S2.1 Linux 双启动子模式
新增 `LinuxBootMode` 枚举：`ALPINE`（现有 direct-kernel）、`UEFI_DISK`（UEFI + 导入镜像）。
`VmConfig` 增加 `linuxBootMode: LinuxBootMode = LinuxBootMode.ALPINE`。

### S2.2 独立磁盘/ISO 字段
新增 DataStore key（不复用 Windows 的 `customImagePath`，避免磁盘/ISO 互相覆盖）：
- `KEY_LINUX_DISK_PATH`（`linux_disk_path`）→ `linuxDiskPath: Flow<String>` + `setLinuxDiskPath()`
- `KEY_LINUX_ISO_PATH`（`linux_iso_path`）→ `linuxIsoPath: Flow<String>` + `setLinuxIsoPath()`
`VmConfig` 增加 `linuxDiskPath: String = ""`、`linuxIsoPath: String = ""`。

### S2.3 引擎命令构造分流
`QemuEngine.buildCommand()` 第 669 行的分支由 `if (!isLinuxMode)` 改为按「是否走 UEFI 镜像路径」判断：
- Windows 模式 → UEFI 镜像路径（现状）
- Linux 模式 + `linuxBootMode == UEFI_DISK` → UEFI 镜像路径（新增，复用现有 qcow2/raw + ISO + 固件逻辑）
- Linux 模式 + `linuxBootMode == ALPINE` → 现有 direct-kernel 路径（不变）

UEFI 固件跟随架构：`arch == X86_64` → OVMF；`arch == ARM64` → AAVMF（复用现有 S2 固件块）。
磁盘用 `linuxDiskPath`，ISO 用 `linuxIsoPath`（Linux 路径不再靠 `.iso` 后缀复用单字段）。
ISO 逻辑统一：路径非空 + 以 `.iso` 结尾 + 文件存在 → 挂 `scsi-cd`。

### S2.4 Payload preflight 分流
`QemuEngine` 第 296 行 preflight：
- Linux + ALPINE → 强制 kernel/initrd/squashfs（现状）
- Linux + UEFI_DISK → 按 arch 检查固件（x86→OVMF、arm64→AAVMF）+ 要求 `linuxDiskPath` 非空且存在
- Windows → 现状不变

### S2.5 Home UI
`BootModeSelector`（架构 chips + Linux/Windows 模式 chips）下方，当 `vmMode == LINUX` 时显示
Linux 子选择器：「内置 Alpine」/「导入镜像 (UEFI)」两枚 chip（新组件 `LinuxBootOptions`，风格对齐
`WindowsBootOptions`）。选「导入镜像」时展示：
- 磁盘镜像选择器（`linuxDiskPath`，SAF，qcow2/raw/img）
- ISO 选择器（`linuxIsoPath`，SAF，iso，可选）
选「内置 Alpine」时保持现有 Linux 资产导入提示。

### S2.6 就绪标记
Linux+UEFI_DISK 走 UEFI 启动，就绪标记应使用 USER_READY（与 Windows 一致），而非 Alpine 的
LINUX_READY。`newBootStageDetector(config)` 按 `vmMode`+`linuxBootMode` 选择标记。

## [S3] Out of Scope
- 不改动 Windows 模式现有行为。
- 不改动 Alpine direct-kernel 路径的现有行为。
- 不做镜像格式转换（qcow2/raw/img 按现有 `diskFormatFor()` 探测）。
- 不新增 x86_64 Linux 镜像的特殊处理（复用架构选择器决定的固件）。

## Tasks
- [x] T1: 新增 `LinuxBootMode` 枚举 + `VmConfig` 字段（linuxBootMode/linuxDiskPath/linuxIsoPath） —
      acceptance: VmEngine.kt 编译通过，VmConfig 具备三个新字段 (covers: S2.1, S2.2)
- [x] T2: SettingsRepository 新增 KEY_LINUX_DISK_PATH/KEY_LINUX_ISO_PATH/KEY_LINUX_BOOT_MODE + Flow + setter —
      acceptance: 编译通过，提供 linuxDiskPath/linuxIsoPath/linuxBootMode Flow 与 setter (covers: S2.2)
- [x] T3: QemuEngine buildCommand 分流 + preflight 分流 + 就绪标记 —
      acceptance: Linux+UEFI_DISK 走 UEFI 镜像路径、preflight 检查固件+磁盘、就绪用 USER_READY (covers: S2.3, S2.4, S2.6)
- [x] T4: HomeViewModel 暴露 linuxBootMode/linuxDiskPath/linuxIsoPath StateFlow + setter —
      acceptance: 编译通过，UI 可收集 (covers: S2.5)
- [x] T5: 新增 LinuxBootOptions 组件 + HomeScreen 接线（含两个 ImagePickerDialog 复用） —
      acceptance: Linux 模式显示 Alpine/导入镜像子选择器，选导入镜像展示磁盘+ISO 选择器 (covers: S2.5)
- [x] T6: 字符串资源 EN+ZH（子模式标签、磁盘/ISO 选择器文案） —
      acceptance: values/strings.xml 与 values-zh/strings.xml 同步新增 (covers: S2.5)
- [x] T7: 构建验证 `gradle :app:assembleDebug` + Shizuku 安装 —
      acceptance: BUILD SUCCESSFUL（55MB APK），安装到设备成功
- [ ] T8: 实机走查（阻塞：设备 VM 卡 error 态，见 devlog §4） —
      acceptance: 首页可见 Linux 子选择器 + 磁盘/ISO 选择器，导入镜像可 UEFI 启动

## Journey log
- 2026-11-23: 全部代码任务 T1–T7 完成，BUILD SUCCESSFUL 并安装。T8 实机走查被设备 VM 卡 error 态阻塞（logcat 被 MIUI 限制无法调试）。用户追加范围：QEMU 高级选项（机器/CPU/磁盘/网卡）待当前 feature 收尾后加，默认性能优先。
