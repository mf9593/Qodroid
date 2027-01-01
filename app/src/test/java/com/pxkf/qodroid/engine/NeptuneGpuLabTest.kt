package com.pxkf.qodroid.engine

import com.pxkf.qodroid.BuildConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeptuneGpuLabTest {
    @Test
    fun `experimental engine requires the runtime switch`() {
        assertFalse(
            NeptuneGpuLab.enabled(VmArch.ARM64, VmMode.WINDOWS, NeptuneGpuLab.MODE, labEnabled = false)
        )
        assertFalse(
            NeptuneGpuLab.enabled(VmArch.ARM64, VmMode.WINDOWS, "auto", labEnabled = true)
        )
        assertFalse(
            NeptuneGpuLab.enabled(VmArch.ARM64, VmMode.LINUX, NeptuneGpuLab.MODE, labEnabled = true)
        )
        assertFalse(
            NeptuneGpuLab.enabled(VmArch.X86_64, VmMode.WINDOWS, NeptuneGpuLab.MODE, labEnabled = true)
        )
        if (BuildConfig.NEPTUNE_LAB) {
            assertTrue(NeptuneGpuLab.available(VmArch.ARM64, VmMode.WINDOWS))
            assertTrue(
                NeptuneGpuLab.enabled(VmArch.ARM64, VmMode.WINDOWS, NeptuneGpuLab.MODE, labEnabled = true)
            )
        }
    }
}
