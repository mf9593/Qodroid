# 实验性 GPU 3D（Neptune）说明

本页记录 Qodroid **本地实验构建**的 Windows ARM64 3D 加速方案（Neptune / Venus）以及如何复现、备份与回退。标准 GitHub 发布 APK 不包含这些实验原生库，也没有实验开关。

## 适用范围

- 仅 **Windows ARM64** 客户机，且只能在 **SM8850 / Adreno 840** 上验证通过。
- 其他骁龙 / Adreno 芯片需要为该 GPU 单独准备匹配的 Turnip 驱动，否则可能无法枚举 GPU、渲染失败或崩溃。
- 默认引擎与标准 APK 的 `virtio-gpu` 2D 路径完全不受影响；实验引擎仅在运行时开关开启并使用 Neptune GPU 时启用。

## 标准构建与本地实验构建

`app/build.gradle.kts` 会自动检测 `build/gpu3d/jniLibs`（已被 `.gitignore` 忽略，不随仓库分发）：

- `build/gpu3d/jniLibs` 不存在：构建标准 APK，`BuildConfig.NEPTUNE_LAB=false`，不打包实验库，QEMU 设置不显示「实验性 GPU 3D（Neptune）」开关；GitHub Actions 走这条路径。
- `build/gpu3d/jniLibs` 存在：debug/release 构建自动打包实验库，版本名追加 `-Experimental`，`BuildConfig.NEPTUNE_LAB=true`。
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
- 驱动来源（GitHub 上游）：
  - `viogpu3d` 内核/UMD 驱动：<https://github.com/utmapp/viogpu-wddm>（`neptune` 分支，构建提交 `d25bb08c4a9cfb034f4db9ea9e2982a8be02e86b`，许可 BSD-2-Clause）；
  - Neptune UMD / Venus ICD：<https://github.com/utmapp/mesa>（`neptune` 分支，构建提交 `68b837cda82b83e4778f60dc40b471b0545ea9c3`，Mesa MIT / Apache-2.0 等，按源码 SPDX 保留许可）。
- 驱动二进制与许可文件不随本仓库分发；自行保留来源、构建提交与对应许可证文本。

## 从源码构建与安装实验版（GitHub 不发布实验 APK）

GitHub 仓库与 Release 只提供标准构建；实验库不提交、不随 Release 分发。需要自行按以下步骤复现（GPL/第三方许可合规由构建/分发者自行负责）：

1. 获取 Qodroid 源码：`git clone https://github.com/mf9593/Qodroid.git`。
2. 准备 Android 侧实验库，全部放到 `build/gpu3d/jniLibs/arm64-v8a/`（所有 `.so` 的 `LOAD` 段需 `Align ≥ 0x4000`，可用 `llvm-readelf -l` 检查）：
   - `libaurora-neptune-qemu.so`：QEMU（GPL-2.0，上游镜像 <https://github.com/qemu/qemu>，引擎补丁与构建脚本 <https://github.com/mf9593/qemu-henge>）。在 qemu-henge 根目录执行 `GPU3D=1 RUTABAGA_PREFIX=/path/to/rutabaga/prefix ./build.sh --fresh`（或 `./build.sh --gpu3d --fresh`），脚本会应用 <https://github.com/mf9593/qemu-henge/tree/main/patches/experimental> 的四个已验证实验补丁并配置 `--enable-rutabaga-gfx`（需要 `RUTABAGA_PREFIX` 下有 `lib/pkgconfig/rutabaga_gfx_ffi.pc`），产物为 `$BUILD/q-henge`；
   - `libavmvirgl.so`、`libaurora-neptune-render.so`：UTM `virglrenderer` 的 `neptune` 分支（<https://github.com/utmapp/virglrenderer>，提交 `dd0652b13e`），分别对应 `libvirglrenderer.so` 与 `virgl_render_server`；
   - `librutabaga_gfx_ffi.so`：Rust `aarch64-linux-android` 构建的 `rutabaga_gfx_ffi`（Magma `481477db` + Neptune FFI）；
   - `libavmvk.so`：自定义 `libvulkan.so.1` loader；
   - `libdxvk_d3d11.so`、`libdxvk_dxgi.so`：headless DXVK 2.7.1，取自 <https://github.com/osy/dxvk> 提交 `a2d7cdf0fa`（含 Neptune min16 修复），并将库内 `libvulkan.so` 字符串替换为 `libavmvk.so`；
   - `libvkd3d-proton-d3d12.so`、`libvkd3d-proton-d3d12core.so`：<https://github.com/osy/vkd3d-proton> `neptune` 分支提交 `074694ea4b47`，按 Android ARM64 交叉构建并为 headless 调整必需扩展，`core` 内 `libvulkan.so.1` 字符串替换为 `libavmvk.so`；
   - `libturnip.so`：Turnip A840 DRNAS H3.0 预编译二进制（本仓库不提供），来源 <https://github.com/Frane12/Testturnip/releases/tag/drnas-a840-h3.0-decision-cache-mesa27>，解压 `libvulkan_freedreno.so` 后使用；该版本源码未公开，仅供按作者发布说明与 Mesa 许可使用/再分发；
   - `libc++_shared.so`：Android NDK 运行库。
3. 构建 APK：`sh gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon`，产物为 `app/build/outputs/apk/debug/app-debug.apk`；检测到实验库时版本名显示 `2.1.0-Experimental`，无实验库时为 `2.1.0`（强制标准版加 `-PauroraNeptuneLab=false`）。
4. 安装到 Android：`adb push app/build/outputs/apk/debug/app-debug.apk /data/local/tmp/qodroid-debug.apk` 后 `adb shell pm install -r -t --user 0 /data/local/tmp/qodroid-debug.apk`；也可把 APK 复制到手机存储后安装。注意本地 debug 签名与 GitHub Release 的签名可能不同，覆盖安装失败时需先备份数据再卸载旧版。
5. 准备 Windows 客机：建议使用独立 qcow2 覆盖层（不要改动基础 Windows 镜像）；在客机管理员命令提示符安装 UTM `viogpu3d` 驱动（`pnputil /add-driver ...\viogpu3d.inf /install`）并重启；随后在应用 **QEMU 设置 → 显示设备** 打开「实验性 GPU 3D（Neptune）」，启动 Windows ARM64 客机。

## 已验证项目

- D3D11：硬件设备创建、清屏与 2048×2048 读回一致。
- D3D12：`D3D12CreateDevice(HARDWARE, 11_0)`、命令队列、清屏 + 拷贝 + CPU 读回 2048×2048 一致。
- Vulkan：`vkcube.exe` 连续渲染（窗口内可见旋转立方体），`--c 180` 正常退出。
- 应用内开关：关闭时默认 QEMU 引擎与参数不变；开启时自动切换实验引擎与回环 VNC。

## 已知限制

- 当前仅 SM8850 / Adreno 840 验证；其他芯片无通用保证。
- D3D12 的 `/dev/udmabuf` 访问受权限限制时会从 shmem heap 回退到 host heap；启动期可能仍有 `object table` 创建失败告警，未阻塞已测渲染路径。
- 未验证 D3D12 交换链（不强制 `VK_KHR_swapchain`）、计算着色器、D3D12 游戏、x64 应用长时间稳定性。
