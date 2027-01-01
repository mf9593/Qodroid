# 实验性 GPU 3D（Neptune）说明

本页记录 Qodroid **本地实验构建**的 Windows ARM64 3D 加速方案（Neptune / Venus）以及如何复现、备份与回退。标准 GitHub 发布 APK 不包含这些实验原生库，也没有实验开关。

## 适用范围

- 仅 **Windows ARM64** 客户机，且只能在 **SM8850 / Adreno 840** 上验证通过。
- 其他骁龙 / Adreno 芯片需要为该 GPU 单独准备匹配的 Turnip 驱动，否则可能无法枚举 GPU、渲染失败或崩溃。
- 默认引擎与标准 APK 的 `virtio-gpu` 2D 路径完全不受影响；实验引擎仅在运行时开关开启并使用 Neptune GPU 时启用。

## 标准构建与本地实验构建

`app/build.gradle.kts` 会自动检测 `build/gpu3d/jniLibs`（已被 `.gitignore` 忽略，不随仓库分发）：

- `build/gpu3d/jniLibs` 不存在：构建标准 APK，`BuildConfig.NEPTUNE_LAB=false`，不打包实验库，QEMU 设置不显示「实验性 GPU 3D（Neptune）」开关；GitHub Actions 走这条路径。
- `build/gpu3d/jniLibs` 存在：debug 构建自动打包实验库，版本名追加 `-Neptune`，`BuildConfig.NEPTUNE_LAB=true`。
- `-PauroraNeptuneLab=false`：强制构建标准 APK（即使本地已暂存实验库）。
- `-PauroraNeptuneLab=true`：强制要求实验库；若未暂存则构建直接报错。

本地实验库需要暂存到 `build/gpu3d/jniLibs/arm64-v8a/`，包含：

- `libaurora-neptune-qemu.so`：启用 Rutabaga / Neptune 支持的实验 QEMU 引擎；
- `libaurora-neptune-render.so`、`libavmvirgl.so`、`libavmvk.so`、`librutabaga_gfx_ffi.so`、`libc++_shared.so`：Neptune/Venus 渲染服务与依赖；
- `libturnip.so`：当前为 Turnip A840 DRNAS H3.0 构建（**仅本地自用/备份，不提交、不随 GitHub 构建发布**；其私有 H3 增量源码未公开，再分发前需先解决源码与许可问题）；
- `libdxvk_d3d11.so`、`libdxvk_dxgi.so`：headless DXVK 2.7.1（D3D11）；
- `libvkd3d-proton-d3d12.so`、`libvkd3d-proton-d3d12core.so`：vkd3d-proton 3.1.0（D3D12）。

所有 arm64 `.so` 的 `LOAD` 段需满足 16 KB 页对齐（`Align ≥ 0x4000`）。

## 应用内开关

- 入口：**QEMU 设置 → 显示设备 → 实验性 GPU 3D（Neptune）**，默认关闭，仅 ARM64 Windows 模式显示。
- 开启：自动选择 `neptune-lab` GPU 模式，运行时使用实验引擎 `libaurora-neptune-qemu.so`、Neptune/Venus 与回环 VNC（`127.0.0.1:5901`，`display=venus,head=0`），并保留 ramfb 回退。
- 关闭：关闭实验开关，GPU 模式回退为 `auto`，启动使用默认 `libqemu-system-aarch64.so` 与原有 2D 显示路径。
- 远程控制接口同样支持：`qemu-set neptune=1|0`、`qemu-set gpu=neptune-lab`、`qemu-get` 返回 `neptune=true|false`。
- 开关变更在**下次启动 VM** 时生效。

## Windows 客机驱动与覆盖层

- 不要修改基础 Windows 镜像；建议基于原镜像创建覆盖层 qcow2（例如 `26h2-gpu3d.qcow2`，backing 为日常镜像），在覆盖层内安装驱动并测试。
- 客机需要安装 UTM 的 `viogpu3d-arm64x-signed` Windows 驱动（管理员命令提示符）：
  ```bat
  pnputil /add-driver d:\drivers\viogpu3d\viogpu3d.inf /install
  ```
  安装后重启客机，设备管理器中应出现 `Red Hat VirtIO GPU 3D controller`。
- 驱动备份与许可见本机 `/storage/emulated/0/Download/gpu3d-driver-backup/`（不在仓库内）：
  - `windows-viogpu3d-arm64x/`：viogpu3d v0.6 + Neptune UMD / Venus ICD（UTM 开源：viogpu-wddm BSD-2-Clause，Mesa MIT / Apache-2.0）；
  - `android-turnip-a840/`：Turnip A840 DRNAS H3.0 二进制与来源说明（仅本地自用）；
  - `licenses/` 与 `SHA256SUMS.txt`。

## 已验证项目

- D3D11：硬件设备创建、清屏与 2048×2048 读回一致。
- D3D12：`D3D12CreateDevice(HARDWARE, 11_0)`、命令队列、清屏 + 拷贝 + CPU 读回 2048×2048 一致。
- Vulkan：`vkcube.exe` 连续渲染（窗口内可见旋转立方体），`--c 180` 正常退出。
- 应用内开关：关闭时默认 QEMU 引擎与参数不变；开启时自动切换实验引擎与回环 VNC。

## 已知限制

- 当前仅 SM8850 / Adreno 840 验证；其他芯片无通用保证。
- D3D12 的 `/dev/udmabuf` 访问受权限限制时会从 shmem heap 回退到 host heap；启动期可能仍有 `object table` 创建失败告警，未阻塞已测渲染路径。
- 未验证 D3D12 交换链（不强制 `VK_KHR_swapchain`）、计算着色器、D3D12 游戏、x64 应用长时间稳定性。
