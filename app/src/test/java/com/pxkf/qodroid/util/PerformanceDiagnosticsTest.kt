package com.pxkf.qodroid.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PerformanceDiagnosticsTest {

    /** Sampler with injected clock + /proc source so the math is deterministic off-device. */
    private fun sampler(
        now: () -> Long,
        proc: () -> ProcSnapshot?,
    ) = PerformanceDiagnostics(nowMs = now, procReader = proc)

    /**
     * A snapshot as a MODERN DEVICE sees it: /proc/stat and /proc/vmstat are
     * SELinux-blocked (null), but /proc/meminfo is readable.
     */
    private fun lockedSnapshot(
        swapFree: Long = 8_808_038L,
    ) = ProcSnapshot(
        cpuTotalTicks = null,
        cpuIdleTicks = null,
        swapInPages = null,
        swapOutPages = null,
        memTotalKb = 15_728_640L,
        memAvailableKb = 2_731_428L,
        swapTotalKb = 16_777_216L,
        swapFreeKb = swapFree,
    )

    /** A snapshot from a device where /proc is fully readable. */
    private fun openSnapshot(
        total: Long = 0L,
        idle: Long = 0L,
        swapIn: Long = 0L,
        swapOut: Long = 0L,
        swapFree: Long = 8_808_038L,
    ) = ProcSnapshot(
        cpuTotalTicks = total,
        cpuIdleTicks = idle,
        swapInPages = swapIn,
        swapOutPages = swapOut,
        memTotalKb = 15_728_640L,
        memAvailableKb = 2_731_428L,
        swapTotalKb = 16_777_216L,
        swapFreeKb = swapFree,
    )

    // ── Locked-down device (the common case) ─────────────────────────────────

    @Test
    fun sample_returnsNullOnFirstCall() {
        var now = 1_000L
        val s = sampler(now = { now }, proc = { lockedSnapshot() })
        assertNull(s.sample(vmCpuBudgetPercent = 0f, cpuTempC = null))
    }

    @Test
    fun sample_returnsNullWhenEvenMeminfoIsBlocked() {
        var now = 1_000L
        val s = sampler(now = { now }, proc = { null })
        assertNull(s.sample(0f, null))
        now = 2_000L
        assertNull(s.sample(0f, null))
    }

    @Test
    fun sample_stillYieldsMemoryOnALockedDownDevice() {
        var now = 0L
        var snap = lockedSnapshot()
        val s = sampler(now = { now }, proc = { snap })
        assertNull(s.sample(0f, null)) // warm-up

        now = 1_000L
        snap = lockedSnapshot()
        val out = s.sample(0f, null)!!
        // CPU + paging are unavailable, but the memory half still works.
        assertNull(out.hostCpuPercent)
        assertNull(out.swapInKbPerSec)
        assertNull(out.swapOutKbPerSec)
        assertEquals(15_360L, out.memTotalMb)
        assertEquals(2_667L, out.memAvailableMb)
        assertEquals(16_384L, out.swapTotalMb)
        assertEquals(7_782L, out.swapUsedMb)
        assertEquals(0L, out.swapNetKbPerSec) // swap level did not move
    }

    @Test
    fun sample_derivesNetPagingRateFromSwapLevel() {
        var now = 0L
        var snap = lockedSnapshot(swapFree = 8_808_038L)
        val s = sampler(now = { now }, proc = { snap })
        assertNull(s.sample(0f, null)) // warm-up

        // Swap level fell by 102,400 KB over 1s -> 100 MB/s of net paging.
        now = 1_000L
        snap = lockedSnapshot(swapFree = 8_910_438L)
        val out = s.sample(0f, null)!!
        assertEquals(102_400L, out.swapNetKbPerSec)
    }

    // ── Open device ───────────────────────────────────────────────────────────

    @Test
    fun sample_computesAllCoreBusyPercent() {
        var now = 0L
        var snap = openSnapshot(total = 0L, idle = 0L)
        val s = sampler(now = { now }, proc = { snap })
        assertNull(s.sample(0f, null)) // warm-up

        // +400 ticks over 1s at 100Hz on 4 cores = full budget; 100 idle
        // (iowait counts as not-busy) -> 300/400 = 75% busy.
        now = 1_000L
        snap = openSnapshot(total = 400L, idle = 100L)
        val out = s.sample(0f, null)!!
        assertNotNull(out.hostCpuPercent)
        assertEquals(75f, out.hostCpuPercent!!, 0.01f)
    }

    @Test
    fun sample_swapRateUsesPageSizeAndElapsed() {
        var now = 0L
        var snap = openSnapshot(swapIn = 0L, swapOut = 0L)
        val s = sampler(now = { now }, proc = { snap })
        assertNull(s.sample(0f, null)) // warm-up

        // 100 pages in + 50 out over 1s at 4096 B/page = 400 + 200 KB/s.
        now = 1_000L
        snap = openSnapshot(swapIn = 100L, swapOut = 50L)
        val out = s.sample(0f, null)!!
        assertEquals(400L, out.swapInKbPerSec)
        assertEquals(200L, out.swapOutKbPerSec)
        assertEquals(600L, out.swapTotalKbPerSec)
    }

    @Test
    fun sample_neverReportsNegativeRates() {
        var now = 0L
        var snap = openSnapshot(total = 1_000L, idle = 500L, swapIn = 1_000L, swapOut = 1_000L)
        val s = sampler(now = { now }, proc = { snap })
        assertNull(s.sample(0f, null)) // warm-up

        // Counter went backwards (a CPU hotplug / swapoff event): clamp to 0
        // rather than reporting a negative rate.
        now = 1_000L
        snap = openSnapshot(total = 900L, idle = 400L, swapIn = 900L, swapOut = 900L)
        val out = s.sample(0f, null)!!
        assertEquals(0f, out.hostCpuPercent!!, 0.01f)
        assertEquals(0L, out.swapInKbPerSec)
        assertEquals(0L, out.swapOutKbPerSec)
    }

    @Test
    fun sample_carriesVmBudgetAndTemperatureThrough() {
        var now = 0L
        var snap = openSnapshot()
        val s = sampler(now = { now }, proc = { snap })
        assertNull(s.sample(0f, null)) // warm-up

        now = 1_000L
        snap = openSnapshot()
        val out = s.sample(42f, 71.5f)!!
        assertEquals(42f, out.vmCpuBudgetPercent, 0.01f)
        assertEquals(71.5f, out.cpuTempC!!, 0.01f)
    }

    // ── Classification ────────────────────────────────────────────────────────

    private fun sample(
        hostCpu: Float? = 10f,
        vmBudget: Float = 10f,
        swapKbPerSec: Long = 0L,
        memAvailableMb: Long = 8_000L,
        swapUsedMb: Long = 0L,
        tempC: Float? = 40f,
    ) = DiagnosticsSample(
        hostCpuPercent = hostCpu,
        vmCpuBudgetPercent = vmBudget,
        swapInKbPerSec = swapKbPerSec,
        swapOutKbPerSec = 0L,
        swapNetKbPerSec = 0L,
        swapUsedMb = swapUsedMb,
        swapTotalMb = 16_000L,
        memAvailableMb = memAvailableMb,
        memTotalMb = 16_000L,
        cpuTempC = tempC,
    )

    @Test
    fun classify_nullIsNoBottleneck() {
        assertEquals(Bottleneck.NONE, PerformanceDiagnostics.classify(null))
    }

    @Test
    fun classify_memoryWinsOverCpuAndThermal() {
        // Thrashing at 8 MB/s even with a hot, saturated phone: memory is the
        // actionable answer, and "add vCPUs" would be harmful.
        val s = sample(
            hostCpu = 95f,
            vmBudget = 95f,
            swapKbPerSec = PerformanceDiagnostics.SWAP_THRASH_KB_PER_SEC,
            tempC = 80f,
        )
        assertEquals(Bottleneck.MEMORY, PerformanceDiagnostics.classify(s))
    }

    @Test
    fun classify_memoryFallsBackToNetRateWhenVmstatBlocked() {
        // No /proc/vmstat, but the swap LEVEL is moving at 10 MB/s: still memory.
        val s = sample(
            hostCpu = null,
            swapKbPerSec = 0L,
            memAvailableMb = 300L,
            swapUsedMb = 6_000L,
            tempC = 45f,
        ).copy(swapNetKbPerSec = PerformanceDiagnostics.SWAP_THRASH_KB_PER_SEC + 2_048)
        assertEquals(Bottleneck.MEMORY, PerformanceDiagnostics.classify(s))
    }

    @Test
    fun classify_lowFreeRamWithSwapInUseIsMemory() {
        val s = sample(hostCpu = null, memAvailableMb = 300L, swapUsedMb = 6_000L)
        assertEquals(Bottleneck.MEMORY, PerformanceDiagnostics.classify(s))
    }

    @Test
    fun classify_saturatedHostWithIdleGuestIsHostCpu() {
        val s = sample(hostCpu = 90f, vmBudget = 30f)
        assertEquals(Bottleneck.HOST_CPU, PerformanceDiagnostics.classify(s))
    }

    @Test
    fun classify_saturatedHostWithBusyGuestIsVmCpu() {
        val s = sample(hostCpu = 90f, vmBudget = 90f)
        assertEquals(Bottleneck.VM_CPU, PerformanceDiagnostics.classify(s))
    }

    @Test
    fun classify_busyGuestIsVmCpuEvenWithoutHostCpu() {
        // Locked-down device: no whole-phone CPU, but the guest is maxing its
        // own budget, so we can still point at the VM.
        val s = sample(hostCpu = null, vmBudget = 90f)
        assertEquals(Bottleneck.VM_CPU, PerformanceDiagnostics.classify(s))
    }

    @Test
    fun classify_thermalOnlyWhenNothingElseLimits() {
        assertEquals(Bottleneck.THERMAL, PerformanceDiagnostics.classify(sample(tempC = 70f)))
        // Cool phone, light load -> no bottleneck.
        assertEquals(Bottleneck.NONE, PerformanceDiagnostics.classify(sample(tempC = 45f)))
    }

    @Test
    fun classify_nullHostCpuIsNeverHostCpu() {
        // Guest idle + no host CPU reading + cool: must not claim a bottleneck.
        val s = sample(hostCpu = null, vmBudget = 10f, tempC = 40f)
        assertEquals(Bottleneck.NONE, PerformanceDiagnostics.classify(s))
    }
}
