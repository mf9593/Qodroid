/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 *
 * Host-side performance diagnosis: tells the user WHICH layer is the bottleneck
 * instead of a wall of numbers.
 *
 * The CPU path (henge / TCG, aio, virtio) is already tuned near the rootless
 * ceiling, so the interesting question on a phone is never "is QEMU slow?" but
 * "is the phone out of RAM, out of CPU, or throttling?". The three are
 * indistinguishable from a laggy guest, and they have opposite fixes:
 *
 *   MEMORY  - zram is swapping hard. Adding vCPUs makes it WORSE (more cores
 *             faulting on the same compressed pages). Lower guest RAM instead.
 *   HOST_CPU- the phone itself is saturated by other apps; the VM is starved.
 *   VM_CPU  - the guest genuinely wants more than its allocated vCPUs.
 *   THERMAL - the SoC is hot enough that the governor is likely shaving clocks.
 *
 * IMPORTANT - /proc is largely SELinux-blocked for a third-party app. On a
 * modern device (verified on Android 16) an app CANNOT read:
 *
 *     /proc/stat     (whole-phone CPU)     -> EACCES
 *     /proc/vmstat   (per-second paging)   -> EACCES
 *     /proc/loadavg  (load average)        -> EACCES
 *
 * but it CAN read:
 *
 *     /proc/meminfo                    -> RAM + swap levels
 *     /proc/[own pid]/stat             -> the VM's CPU (same uid as the app)
 *     /sys/class/thermal/...           -> temperatures
 *
 * So every signal here is OPTIONAL and the sampler reports null for the ones
 * the kernel refused; [classify] works with whatever subset survived. The UI
 * hides the rows that came back null rather than showing a permanent dash.
 * All rates are deltas between two samples taken on the Status screen's 2s
 * polling loop, so nothing runs continuously in the background.
 */
package com.pxkf.qodroid.util

import android.os.SystemClock
import java.io.File

/**
 * One diagnosed instant. Rates are per-second deltas since the previous sample.
 *
 * @param hostCpuPercent  whole-phone CPU busy 0..100, or null when /proc/stat is
 *                        blocked (the common case on modern Android).
 * @param vmCpuBudgetPercent  VM CPU as a share of its ALLOCATED vCPUs (0..100),
 *                            i.e. what [VmLoadSampler] reports. 100 means the
 *                            guest is using every vCPU it was given.
 * @param swapInKbPerSec / swapOutKbPerSec  zram paging throughput, or null when
 *                            /proc/vmstat is blocked.
 * @param swapNetKbPerSec  how fast the swap-in-use level is changing, derived
 *                            from /proc/meminfo (always readable). This is the
 *                            NET of swap-in minus swap-out, so it under-reports
 *                            a balanced thrash — but a large value is still
 *                            proof that memory is moving in and out of zram.
 * @param cpuTempC  hottest CPU-zone temperature, or null when no sensor is
 *                  readable (some OEMs lock /sys/class/thermal down).
 */
data class DiagnosticsSample(
    val hostCpuPercent: Float?,
    val vmCpuBudgetPercent: Float,
    val swapInKbPerSec: Long?,
    val swapOutKbPerSec: Long?,
    val swapNetKbPerSec: Long,
    val swapUsedMb: Long,
    val swapTotalMb: Long,
    val memAvailableMb: Long,
    val memTotalMb: Long,
    val cpuTempC: Float?,
) {
    /** Precise combined paging throughput, or null without /proc/vmstat. */
    val swapTotalKbPerSec: Long? get() = swapInKbPerSec?.let { it + (swapOutKbPerSec ?: 0L) }

    /** Best-available paging throughput: the precise one, else the net estimate. */
    val bestSwapKbPerSec: Long get() = swapTotalKbPerSec ?: swapNetKbPerSec
}

/** Which layer is currently the limiting factor. */
enum class Bottleneck { NONE, MEMORY, HOST_CPU, VM_CPU, THERMAL }

/** A point-in-time reading of the /proc files the sampler diffs. */
data class ProcSnapshot(
    val cpuTotalTicks: Long?,
    val cpuIdleTicks: Long?,
    val swapInPages: Long?,
    val swapOutPages: Long?,
    val memTotalKb: Long,
    val memAvailableKb: Long,
    val swapTotalKb: Long,
    val swapFreeKb: Long,
)

class PerformanceDiagnostics(
    private val clockHz: Long = 100L,
    private val pageSizeBytes: Long = 4096L,
    // Injected so the math is unit-testable off-device.
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val procReader: () -> ProcSnapshot? = { readProcSnapshot() },
) {
    private var last: ProcSnapshot? = null
    private var lastTimeMs: Long? = null

    fun reset() {
        last = null
        lastTimeMs = null
    }

    /**
     * Returns null only on the very first call (no delta yet). Unlike
     * [VmLoadSampler.sampleCpuPercent], a locked-down /proc does NOT make this
     * return null forever: /proc/meminfo is readable almost everywhere, so the
     * memory half of the diagnosis still works. Callers distinguish "warming up"
     * from "nothing available" via the nullable fields on the sample itself.
     */
    fun sample(
        vmCpuBudgetPercent: Float,
        cpuTempC: Float?,
    ): DiagnosticsSample? {
        val snap = procReader() ?: return null
        val now = nowMs()
        val prev = last
        val prevTime = lastTimeMs
        last = snap
        lastTimeMs = now
        if (prev == null || prevTime == null) return null

        val deltaSec = (now - prevTime) / 1000.0
        if (deltaSec <= 0.0) return null

        // Whole-phone CPU: only when the kernel let us read /proc/stat.
        val hostCpu = if (snap.cpuTotalTicks != null && prev.cpuTotalTicks != null) {
            val deltaTotal = (snap.cpuTotalTicks - prev.cpuTotalTicks).coerceAtLeast(0)
            val deltaIdle = ((snap.cpuIdleTicks ?: 0L) - (prev.cpuIdleTicks ?: 0L)).coerceAtLeast(0)
            // The aggregate line already sums every core and grows by clockHz
            // ticks per core per second, so busy/total IS all-core utilization
            // without needing the core count.
            if (deltaTotal <= 0L) {
                0f
            } else {
                ((deltaTotal - deltaIdle).toFloat() / deltaTotal.toFloat() * 100f).coerceIn(0f, 100f)
            }
        } else {
            null
        }

        // Precise paging rate from /proc/vmstat, when readable.
        val swapIn = if (snap.swapInPages != null && prev.swapInPages != null) {
            val pages = (snap.swapInPages - prev.swapInPages).coerceAtLeast(0)
            (pages * pageSizeBytes / 1024.0 / deltaSec).toLong()
        } else {
            null
        }
        val swapOut = if (snap.swapOutPages != null && prev.swapOutPages != null) {
            val pages = (snap.swapOutPages - prev.swapOutPages).coerceAtLeast(0)
            (pages * pageSizeBytes / 1024.0 / deltaSec).toLong()
        } else {
            null
        }

        // Net swap movement from /proc/meminfo, which is readable even where
        // vmstat is not. Absolute value: a falling level is just as much proof
        // of paging as a rising one.
        val usedNow = (snap.swapTotalKb - snap.swapFreeKb).coerceAtLeast(0)
        val usedPrev = (prev.swapTotalKb - prev.swapFreeKb).coerceAtLeast(0)
        val swapNet = (kotlin.math.abs(usedNow - usedPrev) / deltaSec).toLong()

        return DiagnosticsSample(
            hostCpuPercent = hostCpu,
            vmCpuBudgetPercent = vmCpuBudgetPercent.coerceIn(0f, 100f),
            swapInKbPerSec = swapIn,
            swapOutKbPerSec = swapOut,
            swapNetKbPerSec = swapNet,
            swapUsedMb = (usedNow / 1024L).coerceAtLeast(0L),
            swapTotalMb = (snap.swapTotalKb / 1024L).coerceAtLeast(0L),
            memAvailableMb = (snap.memAvailableKb / 1024L).coerceAtLeast(0L),
            memTotalMb = (snap.memTotalKb / 1024L).coerceAtLeast(0L),
            cpuTempC = cpuTempC,
        )
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")
        /** Combined paging throughput above which the phone is thrashing, not just paging. */
        const val SWAP_THRASH_KB_PER_SEC: Long = 8 * 1024L
        /** Free RAM below which the phone is under real memory pressure. */
        const val LOW_MEM_AVAILABLE_MB: Long = 512L
        /** Whole-phone CPU busy above which the host itself is the constraint. */
        const val HOST_CPU_BUSY_PERCENT: Float = 85f
        /** Guest CPU share of its own budget above which the guest wants more vCPUs. */
        const val VM_CPU_BUSY_PERCENT: Float = 80f
        /** SoC temperature at which the governor is likely already trimming clocks. */
        const val THERMAL_CELSIUS: Float = 65f

        /**
         * Reads every source independently, so one blocked file does not take
         * down the others. Returns null only when even /proc/meminfo is unreadable.
         */
        fun readProcSnapshot(): ProcSnapshot? {
            val mem = readMeminfo() ?: return null
            val cpu = readAggregateCpu()
            val vmstat = readVmstat()
            return ProcSnapshot(
                cpuTotalTicks = cpu?.first,
                cpuIdleTicks = cpu?.second,
                swapInPages = vmstat?.first,
                swapOutPages = vmstat?.second,
                memTotalKb = mem.first,
                memAvailableKb = mem.second,
                swapTotalKb = mem.third,
                swapFreeKb = mem.fourth,
            )
        }

        /** Aggregate "cpu " line of /proc/stat as (total, idle+iowait) ticks, or null if blocked. */
        private fun readAggregateCpu(): Pair<Long, Long>? = try {
            val line = File("/proc/stat").useLines { lines ->
                lines.firstOrNull { it.startsWith("cpu ") }
            } ?: return null
            // Drop the "cpu" label, then sum every counter. Field 3 is idle and
            // field 4 is iowait; iowait counts as not-busy (the core is parked
            // waiting on IO, so adding CPU cannot help).
            val fields = line.trim().split(WHITESPACE).drop(1).mapNotNull { it.toLongOrNull() }
            // Fields 0..7 are user..steal; guest/guest_nice (8,9) are already
            // included in user/nice, so summing them would double-count.
            val counters = fields.take(8)
            if (counters.isEmpty()) null else Pair(counters.sum(), (fields.getOrNull(3) ?: 0L) + (fields.getOrNull(4) ?: 0L))
        } catch (_: Exception) {
            // EACCES on a locked-down device — the UI hides the CPU row.
            null
        }

        private fun readVmstat(): Pair<Long, Long>? = try {
            var swapIn: Long? = null
            var swapOut: Long? = null
            File("/proc/vmstat").useLines { lines ->
                for (raw in lines) {
                    if (raw.startsWith("pswpin ")) swapIn = raw.substringAfter(' ').trim().toLongOrNull()
                    else if (raw.startsWith("pswpout ")) swapOut = raw.substringAfter(' ').trim().toLongOrNull()
                }
            }
            if (swapIn == null && swapOut == null) null else Pair(swapIn ?: 0L, swapOut ?: 0L)
        } catch (_: Exception) {
            null
        }

        private fun readMeminfo(): Quaternary? = try {
            var total = -1L
            var avail = 0L
            var swapTotal = 0L
            var swapFree = 0L
            File("/proc/meminfo").useLines { lines ->
                for (raw in lines) {
                    val value = raw.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: continue
                    when {
                        raw.startsWith("MemTotal:") -> total = value
                        raw.startsWith("MemAvailable:") -> avail = value
                        raw.startsWith("SwapTotal:") -> swapTotal = value
                        raw.startsWith("SwapFree:") -> swapFree = value
                    }
                }
            }
            if (total < 0) null else Quaternary(total, avail, swapTotal, swapFree)
        } catch (_: Exception) {
            null
        }

        private data class Quaternary(
            val first: Long,
            val second: Long,
            val third: Long,
            val fourth: Long,
        )

        /**
         * Classifies [s] into the single most actionable bottleneck, using
         * whichever signals survived the SELinux lockdown.
         *
         * Memory wins over CPU on purpose: when zram is thrashing, CPU numbers
         * are a symptom (cores spinning in compression / page faults) and the
         * advice "add vCPUs" would be actively harmful.
         */
        fun classify(s: DiagnosticsSample?): Bottleneck {
            if (s == null) return Bottleneck.NONE
            if (s.bestSwapKbPerSec >= SWAP_THRASH_KB_PER_SEC) return Bottleneck.MEMORY
            if (s.memAvailableMb <= LOW_MEM_AVAILABLE_MB && s.swapUsedMb > 0L) return Bottleneck.MEMORY
            if (s.vmCpuBudgetPercent >= VM_CPU_BUSY_PERCENT) return Bottleneck.VM_CPU
            val hostBusy = s.hostCpuPercent != null && s.hostCpuPercent >= HOST_CPU_BUSY_PERCENT
            if (hostBusy) return Bottleneck.HOST_CPU
            val temp = s.cpuTempC
            if (temp != null && temp >= THERMAL_CELSIUS) return Bottleneck.THERMAL
            return Bottleneck.NONE
        }
    }
}
