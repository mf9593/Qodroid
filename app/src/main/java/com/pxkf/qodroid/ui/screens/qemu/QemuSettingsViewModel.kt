package com.pxkf.qodroid.ui.screens.qemu

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pxkf.qodroid.data.repository.SettingsRepository
import com.pxkf.qodroid.engine.VmArch
import com.pxkf.qodroid.engine.VmMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class QemuSettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    val cpuModel: StateFlow<String> = settingsRepository.qemuCpuModel
        .stateIn(viewModelScope, SharingStarted.Eagerly, "max")
    val vmArch: StateFlow<VmArch> = settingsRepository.vmArch
        .stateIn(viewModelScope, SharingStarted.Eagerly, VmArch.ARM64)
    val machineType: StateFlow<String> = settingsRepository.qemuMachineType
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val diskInterface: StateFlow<String> = settingsRepository.qemuDiskInterface
        .stateIn(viewModelScope, SharingStarted.Eagerly, "virtio-blk")
    val diskCache: StateFlow<String> = settingsRepository.qemuDiskCache
        .stateIn(viewModelScope, SharingStarted.Eagerly, "writeback")
    val diskAio: StateFlow<String> = settingsRepository.qemuDiskAio
        .stateIn(viewModelScope, SharingStarted.Eagerly, "threads")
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
    val usbController: StateFlow<String> = settingsRepository.qemuUsbController
        .stateIn(viewModelScope, SharingStarted.Eagerly, "qemu-xhci")
    val usbTablet: StateFlow<Boolean> = settingsRepository.qemuUsbTablet
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val tcgThread: StateFlow<String> = settingsRepository.qemuTcgThread
        .stateIn(viewModelScope, SharingStarted.Eagerly, "multi")
    val tbSizeMb: StateFlow<Int> = settingsRepository.qemuTbSizeMb
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val highmem: StateFlow<Boolean> = settingsRepository.qemuHighmem
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val viogpu2d: StateFlow<Boolean> = settingsRepository.qemuViogpu2d
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val bindCores: StateFlow<String> = settingsRepository.qemuBindCores
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val vmMode: StateFlow<VmMode> = settingsRepository.vmMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, VmMode.LINUX)

    fun setCpuModel(v: String) = viewModelScope.launch { settingsRepository.setQemuCpuModel(v) }
    fun setMachineType(v: String) = viewModelScope.launch { settingsRepository.setQemuMachineType(v) }
    fun setDiskInterface(v: String) = viewModelScope.launch { settingsRepository.setQemuDiskInterface(v) }
    fun setDiskCache(v: String) = viewModelScope.launch { settingsRepository.setQemuDiskCache(v) }
    fun setDiskAio(v: String) = viewModelScope.launch { settingsRepository.setQemuDiskAio(v) }
    fun setDiskDiscard(v: String) = viewModelScope.launch { settingsRepository.setQemuDiskDiscard(v) }
    fun setDiskDetectZeroes(v: String) = viewModelScope.launch { settingsRepository.setQemuDiskDetectZeroes(v) }
    fun setNicModel(v: String) = viewModelScope.launch { settingsRepository.setQemuNicModel(v) }
    fun setVgaModel(v: String) = viewModelScope.launch { settingsRepository.setQemuVgaModel(v) }
    fun setGpuMode(v: String) = viewModelScope.launch { settingsRepository.setQemuGpuMode(v) }
    fun setUsbController(v: String) = viewModelScope.launch { settingsRepository.setQemuUsbController(v) }
    fun setUsbTablet(v: Boolean) = viewModelScope.launch { settingsRepository.setQemuUsbTablet(v) }
    fun setTcgThread(v: String) = viewModelScope.launch { settingsRepository.setQemuTcgThread(v) }
    fun setTbSizeMb(v: Int) = viewModelScope.launch { settingsRepository.setQemuTbSizeMb(v) }
    fun setHighmem(v: Boolean) = viewModelScope.launch { settingsRepository.setQemuHighmem(v) }
    fun setViogpu2d(v: Boolean) = viewModelScope.launch { settingsRepository.setQemuViogpu2d(v) }
    fun setBindCores(v: String) = viewModelScope.launch { settingsRepository.setQemuBindCores(v) }
}
