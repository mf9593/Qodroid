package com.pxkf.qodroid.ui.screens.qemu

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.data.repository.SettingsRepository
import com.pxkf.qodroid.engine.LinuxBootMode
import com.pxkf.qodroid.engine.NeptuneGpuLab
import com.pxkf.qodroid.engine.QemuCapabilities
import com.pxkf.qodroid.engine.VmArch
import com.pxkf.qodroid.engine.VmMode
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class QemuSettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    val cpuModel: StateFlow<String> = settingsRepository.qemuCpuModel
        .stateIn(viewModelScope, SharingStarted.Eagerly, "max")
    val vmArch: StateFlow<VmArch> = settingsRepository.vmArch
        .stateIn(viewModelScope, SharingStarted.Eagerly, VmArch.ARM64)
    val machineType: StateFlow<String> = settingsRepository.qemuMachineType
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val diskInterface: StateFlow<String> = settingsRepository.qemuDiskInterface
        .stateIn(viewModelScope, SharingStarted.Eagerly, "virtio-blk")
    val secondDiskInterface: StateFlow<String> = settingsRepository.qemuSecondDiskInterface
        .stateIn(viewModelScope, SharingStarted.Eagerly, "virtio-blk")
    val isoInterface: StateFlow<String> = settingsRepository.qemuIsoInterface
        .stateIn(viewModelScope, SharingStarted.Eagerly, "auto")
    val soundCard: StateFlow<String> = settingsRepository.qemuSoundCard
        .stateIn(viewModelScope, SharingStarted.Eagerly, "none")
    val diskCache: StateFlow<String> = settingsRepository.qemuDiskCache
        .stateIn(viewModelScope, SharingStarted.Eagerly, "writeback")
    val diskAio: StateFlow<String> = settingsRepository.qemuDiskAio
        .stateIn(viewModelScope, SharingStarted.Eagerly, "threads")
    /**
     * Whether the bundled QEMU for the current arch actually implements
     * `aio=native` (it needs libaio). The engine silently degrades to `threads`
     * when it does not, so the picker must hide the option — otherwise it would
     * offer a value that is stored but never used.
     */
    val nativeAioSupported: StateFlow<Boolean> = settingsRepository.vmArch
        .map { arch -> withContext(Dispatchers.IO) { QemuCapabilities.supportsNativeAio(context, arch) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val diskDiscard: StateFlow<String> = settingsRepository.qemuDiskDiscard
        .stateIn(viewModelScope, SharingStarted.Eagerly, "unmap")
    val diskDetectZeroes: StateFlow<String> = settingsRepository.qemuDiskDetectZeroes
        .stateIn(viewModelScope, SharingStarted.Eagerly, "unmap")
    val nicModel: StateFlow<String> = settingsRepository.qemuNicModel
        .stateIn(viewModelScope, SharingStarted.Eagerly, "virtio-net-pci")
    val vgaModel: StateFlow<String> = settingsRepository.qemuVgaModel
        .stateIn(viewModelScope, SharingStarted.Eagerly, "std")
    val gpuMode: StateFlow<String> = settingsRepository.qemuGpuMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, "auto")
    val neptuneLabEnabled: StateFlow<Boolean> = settingsRepository.qemuNeptuneLab
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val usbController: StateFlow<String> = settingsRepository.qemuUsbController
        .stateIn(viewModelScope, SharingStarted.Eagerly, "qemu-xhci")
    val usbTablet: StateFlow<Boolean> = settingsRepository.qemuUsbTablet
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val tcgThread: StateFlow<String> = settingsRepository.qemuTcgThread
        .stateIn(viewModelScope, SharingStarted.Eagerly, "multi")
    val tbSizeMb: StateFlow<Int> = settingsRepository.qemuTbSizeMb
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val qemuDns: StateFlow<String> = settingsRepository.qemuDns
        .stateIn(viewModelScope, SharingStarted.Eagerly, "223.5.5.5")
    val qemuTimeSync: StateFlow<Boolean> = settingsRepository.qemuTimeSync
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val qemuAccel: StateFlow<String> = settingsRepository.qemuAccel
        .stateIn(viewModelScope, SharingStarted.Eagerly, "tcg")
    val highmem: StateFlow<Boolean> = settingsRepository.qemuHighmem
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val ioPoll: StateFlow<Boolean> = settingsRepository.qemuIoPoll
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val ramMb: StateFlow<Int> = settingsRepository.vmRamMb
        .stateIn(viewModelScope, SharingStarted.Eagerly, 512)
    val bindCores: StateFlow<String> = settingsRepository.qemuBindCores
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val linuxBootMode: StateFlow<LinuxBootMode> = settingsRepository.linuxBootMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, LinuxBootMode.ALPINE)
    val vmMode: StateFlow<VmMode> = settingsRepository.vmMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, VmMode.LINUX)

    fun setCpuModel(v: String) = viewModelScope.launch { settingsRepository.setQemuCpuModel(v) }
    fun setMachineType(v: String) = viewModelScope.launch { settingsRepository.setQemuMachineType(v) }
    fun setDiskInterface(v: String) = viewModelScope.launch { settingsRepository.setQemuDiskInterface(v) }
    fun setSecondDiskInterface(v: String) = viewModelScope.launch { settingsRepository.setQemuSecondDiskInterface(v) }
    fun setSecondDiskPath(v: String) = viewModelScope.launch { settingsRepository.setSecondDiskPath(v) }
    fun setIsoInterface(v: String) = viewModelScope.launch { settingsRepository.setQemuIsoInterface(v) }
    fun setDiskCache(v: String) = viewModelScope.launch { settingsRepository.setQemuDiskCache(v) }
    fun setDiskAio(v: String) = viewModelScope.launch { settingsRepository.setQemuDiskAio(v) }
    fun setDiskDiscard(v: String) = viewModelScope.launch { settingsRepository.setQemuDiskDiscard(v) }
    fun setDiskDetectZeroes(v: String) = viewModelScope.launch { settingsRepository.setQemuDiskDetectZeroes(v) }
    fun setNicModel(v: String) = viewModelScope.launch { settingsRepository.setQemuNicModel(v) }
    fun setVgaModel(v: String) = viewModelScope.launch { settingsRepository.setQemuVgaModel(v) }
    fun setGpuMode(v: String) = viewModelScope.launch {
        settingsRepository.setQemuGpuMode(v)
        // Keep the explicit app switch in sync with the GPU picker: picking the
        // Neptune device turns the experimental engine on, any other GPU turns
        // the switch off so the default engine stays the safe default.
        val lab = v == NeptuneGpuLab.MODE
        if (settingsRepository.getQemuNeptuneLabSnapshot() != lab) {
            settingsRepository.setQemuNeptuneLab(lab)
        }
    }
    fun setNeptuneLabEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setQemuNeptuneLab(enabled)
        if (enabled) {
            if (NeptuneGpuLab.available(
                    settingsRepository.getVmArchSnapshot(),
                    settingsRepository.getVmModeSnapshot(),
                )
            ) {
                settingsRepository.setQemuGpuMode(NeptuneGpuLab.MODE)
            }
        } else if (settingsRepository.getQemuGpuModeSnapshot() == NeptuneGpuLab.MODE) {
            settingsRepository.setQemuGpuMode("auto")
        }
    }
    fun setUsbController(v: String) = viewModelScope.launch { settingsRepository.setQemuUsbController(v) }
    fun setUsbTablet(v: Boolean) = viewModelScope.launch { settingsRepository.setQemuUsbTablet(v) }
    fun setTcgThread(v: String) = viewModelScope.launch { settingsRepository.setQemuTcgThread(v) }
    fun setTbSizeMb(v: Int) = viewModelScope.launch { settingsRepository.setQemuTbSizeMb(v) }
    fun setQemuDns(v: String) = viewModelScope.launch { settingsRepository.setQemuDns(v) }
    fun setQemuTimeSync(v: Boolean) = viewModelScope.launch { settingsRepository.setQemuTimeSync(v) }
    fun setQemuAccel(v: String) = viewModelScope.launch { settingsRepository.setQemuAccel(v) }
    fun setHighmem(v: Boolean) = viewModelScope.launch { settingsRepository.setQemuHighmem(v) }
    fun setIoPoll(v: Boolean) = viewModelScope.launch { settingsRepository.setQemuIoPoll(v) }
    fun setSoundCard(v: String) = viewModelScope.launch { settingsRepository.setQemuSoundCard(v) }
    fun setBindCores(v: String) = viewModelScope.launch { settingsRepository.setQemuBindCores(v) }
}
