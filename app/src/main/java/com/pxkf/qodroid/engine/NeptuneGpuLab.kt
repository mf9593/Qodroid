package com.pxkf.qodroid.engine

import android.content.Context
import com.pxkf.qodroid.BuildConfig
import java.io.File

internal object NeptuneGpuLab {
    const val MODE = "neptune-lab"
    const val QEMU = "libaurora-neptune-qemu.so"
    const val DEVICE = "virtio-gpu-rutabaga-pci,id=venus,venus=on,neptune=on,hostmem=512M,wsi=surfaceless"
    const val VNC_OPTIONS = ",display=venus,head=0"

    /** True when this APK carries the experimental engine and the guest can use it. */
    fun available(arch: VmArch, mode: VmMode): Boolean =
        BuildConfig.NEPTUNE_LAB && arch == VmArch.ARM64 && mode == VmMode.WINDOWS

    /** The effective runtime gate: the app switch AND the selected GPU mode. */
    fun enabled(arch: VmArch, mode: VmMode, gpu: String, labEnabled: Boolean): Boolean =
        labEnabled && gpu == MODE && available(arch, mode)

    fun env(context: Context): Map<String, String> {
        val native = File(context.applicationInfo.nativeLibraryDir)
        val log = File(context.filesDir, "neptune-renderer")
        check(log.isDirectory || log.mkdirs()) { "Cannot create Neptune log directory" }
        return mapOf(
            "LD_LIBRARY_PATH" to native.absolutePath,
            "AURORA_VENUS_DRIVER_PATH" to File(native, "libturnip.so").absolutePath,
            "RENDER_SERVER_EXEC_PATH" to File(native, "libaurora-neptune-render.so").absolutePath,
            "NPT_D3D11_LIBRARY_PATH" to File(native, "libdxvk_d3d11.so").absolutePath,
            "NPT_DXGI_LIBRARY_PATH" to File(native, "libdxvk_dxgi.so").absolutePath,
            "NPT_D3D12_LIBRARY_PATH" to File(native, "libvkd3d-proton-d3d12.so").absolutePath,
            "DXVK_LOG_PATH" to log.absolutePath,
            "DXVK_WSI_DRIVER" to "Headless",
        ).toMutableMap().apply {
            val shaders = File(log, "shaders")
            if (BuildConfig.DEBUG && shaders.isDirectory) {
                put("DXVK_SHADER_DUMP_PATH", shaders.absolutePath)
            }
        }
    }
}
