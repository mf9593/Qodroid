package com.pxkf.qodroid.engine

import android.content.Context
import java.io.File

/**
 * Debug-only (BuildConfig.DEBUG) engine A/B knobs, read from `files/henge-debug.conf`.
 *
 * One `KEY=VALUE` per line; blank lines and lines starting with `#` are ignored.
 * Two kinds of key are understood:
 *
 *  - `STATS=<seconds>` — appended to the `-accel` argument as `stats=<n>`, which
 *    makes the henge accelerator print its counters to stderr every n seconds
 *    (the drain turns stderr into logcat tag `PodroidVM-err`). Defaults to one
 *    hour (effectively off) inside the engine.
 *  - any other key (e.g. `HV_FM_WIN=1`, `HV_KVA_HIST=1`, `HV_TLBT=0`) — exported
 *    to the QEMU process environment; `accel/henge/engine/core/machine.c` reads
 *    these at init.
 *  - `NVME_IOTHREAD=1`, `NVME_IO_THREADS=1|2|4`, `NVME_IO_QUEUES=1|2|4|8`,
 *    `NVME_CQ_INLINE=1` — AuroraVM NVMe engine options for the Windows arm64
 *    NVMe device (patches 0018–0045).
 *  - `AURORA_FILE_READ_NOWAIT=1`, `AURORA_WFI_POLL_US=N` — extra engine switches.
 *
 * Release builds never read this file: both call sites are behind
 * `BuildConfig.DEBUG`, so a shipped APK always launches plain `-accel henge`
 * with the default environment.
 */
internal object HengeDebugConfig {
    class Config(
        val accelArg: String,
        val env: Map<String, String>,
        /** Debug-only A/B: pre-touch the whole guest RAM (`-mem-prealloc`). */
        val memPrealloc: Boolean = false,
        /** AuroraVM NVMe options (all opt-in, debug builds only). */
        val nvmeIothread: Boolean = false,
        val nvmeIoThreads: Int? = null,
        val nvmeIoQueues: Int? = null,
        val nvmeCqInline: Boolean = false,
    ) {
        fun resolveNvmeIoThreads(): Int =
            nvmeIoThreads ?: if (nvmeIothread) 1 else 0
    }

    /** What a release build always uses when no jit-mb rule applies. */
    val DEFAULT = Config("henge", emptyMap())

    fun read(context: Context, defaultJitMb: Int = 256): Config = runCatching {
        val f = File(context.filesDir, "henge-debug.conf")
        if (!f.isFile) return@runCatching Config(accelArgFor(defaultJitMb, 0), emptyMap())

        var statsSeconds = 0
        var jitMb = defaultJitMb
        var memPrealloc = false
        var nvmeIothread = false
        var nvmeIoThreads: Int? = null
        var nvmeIoQueues: Int? = null
        var nvmeCqInline = false
        val env = HashMap<String, String>()
        f.forEachLine { raw ->
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachLine
            val parts = line.split("=", limit = 2)
            if (parts.size != 2) return@forEachLine
            val key = parts[0].trim()
            val value = parts[1].trim()
            if (key.isEmpty() || value.isEmpty()) return@forEachLine
            when {
                key.equals("STATS", ignoreCase = true) ->
                    statsSeconds = value.toIntOrNull()?.coerceAtLeast(1) ?: statsSeconds
                // The JIT arena, in MB, as `-accel henge,jit-mb=N`. The engine
                // default is 256 MB; when the arena fills it flushes every
                // translated block and retranslates them, which is a visible
                // stall during a Windows boot (measured: 30 full flushes).
                key.equals("JIT_MB", ignoreCase = true) || key.equals("JITMB", ignoreCase = true) ->
                    jitMb = value.toIntOrNull()?.coerceIn(16, 2048) ?: jitMb
                // MEM_PREALLOC=1: `-mem-prealloc`, so QEMU touches every guest page
                // at startup instead of faulting them in during boot. Costs the
                // whole RAM up front (OOM risk when the host is tight) and buys
                // fewer page faults later — an A/B, never a default.
                key.equals("MEM_PREALLOC", ignoreCase = true) ->
                    memPrealloc = value == "1" || value.equals("true", ignoreCase = true)
                key.equals("NVME_IOTHREAD", ignoreCase = true) ->
                    nvmeIothread = value == "1" || value.equals("true", ignoreCase = true)
                key.equals("NVME_IO_THREADS", ignoreCase = true) ->
                    nvmeIoThreads = value.toIntOrNull()?.takeIf { it in listOf(1, 2, 4) }
                key.equals("NVME_IO_QUEUES", ignoreCase = true) ->
                    nvmeIoQueues = value.toIntOrNull()?.takeIf { it in listOf(1, 2, 4, 8) }
                key.equals("NVME_CQ_INLINE", ignoreCase = true) ->
                    nvmeCqInline = value == "1" || value.equals("true", ignoreCase = true)
                // The engine reads its knobs from getenv(); anything else could
                // clobber LD_LIBRARY_PATH / SLIRP_DNS_SERVER, so only allow the
                // engine's own prefixes and the two AuroraVM-only switches.
                key.startsWith("HV_") || key.startsWith("HENGE_") ||
                    key == "AURORA_FILE_READ_NOWAIT" || key == "AURORA_WFI_POLL_US" ->
                    env[key] = value
            }
        }
        Config(
            accelArg = accelArgFor(if (jitMb > 0) jitMb else 0, statsSeconds),
            env = env,
            memPrealloc = memPrealloc,
            nvmeIothread = nvmeIothread,
            nvmeIoThreads = nvmeIoThreads,
            nvmeIoQueues = nvmeIoQueues,
            nvmeCqInline = nvmeCqInline,
        )
    }.getOrDefault(Config(accelArgFor(defaultJitMb, 0), emptyMap()))

    /** `-accel` argument for henge: the arena size plus the optional stats dump. */
    fun accelArgFor(jitMb: Int, statsSeconds: Int): String = buildString {
        append("henge")
        if (jitMb > 0) append(",jit-mb=").append(jitMb)
        if (statsSeconds > 0) append(",stats=").append(statsSeconds)
    }
}
