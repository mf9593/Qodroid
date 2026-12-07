package com.pxkf.qodroid.util

import android.util.Log
import java.util.concurrent.TimeUnit

/**
 * Root detection + CPU governor control for the optional "ROOT performance
 * boost" backend. Uses the device su (Magisk / KernelSU / etc.) to (a) report
 * whether this app can actually get uid 0, and (b) pin the CPU governor to
 * `performance` at hardware max frequency while the VM runs and restore the
 * original governor afterwards.
 *
 * Everything is best-effort and never throws: a device without root, or a
 * denied su prompt, simply makes [isAvailable] false and the boost a no-op.
 */
object RootChecker {
    private const val TAG = "RootChecker"

    /** Only ever cached when TRUE; a false result is re-checked so a later
     *  KernelSU grant is picked up without restarting the app. */
    @Volatile private var cachedAvailable = false
    /** Original per-CPU governors captured before the first boost, to restore.
     *  Null means "this process never applied the boost" — [restoreGovernor]
     *  is then a no-op so it never fights a governor it didn't set. */
    @Volatile private var originalGovernors: String? = null

    /**
     * Runs `su -c <cmd>` and returns its combined output. Stdout is drained on a
     * daemon thread CONCURRENTLY with waiting — a plain "waitFor then read"
     * deadlocks if the child fills the pipe buffer. Bounded by [timeoutMs].
     */
    private fun exec(cmd: String, timeoutMs: Long = 4000): String {
        return try {
            val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            val out = StringBuilder()
            val drain = Thread {
                try {
                    p.inputStream.bufferedReader().use { r -> out.append(r.readText()) }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }
            if (p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                drain.join(500)
            } else {
                p.destroyForcibly()
            }
            out.toString().trim()
        } catch (e: Exception) {
            Log.w(TAG, "su exec failed: ${e.message}")
            ""
        }
    }

    /** True only if `su -c id` really returns uid=0. False is not cached. */
    fun isAvailable(): Boolean {
        if (cachedAvailable) return true
        val ok = exec("id").contains("uid=0")
        if (ok) cachedAvailable = true
        Log.i(TAG, "root available=$ok")
        return ok
    }

    /** Set every CPU to performance + hardware max. Captures originals once. */
    fun applyPerformance(): Boolean {
        if (!isAvailable()) return false
        if (originalGovernors == null) {
            val cur = exec("for c in /sys/devices/system/cpu/cpu*/cpufreq; do " +
                "cat \$c/scaling_governor 2>/dev/null; done")
            if (cur.isNotBlank()) originalGovernors = cur.replace("\n", ",")
        }
        exec("for c in /sys/devices/system/cpu/cpu*/cpufreq; do " +
            "echo performance > \$c/scaling_governor 2>/dev/null; " +
            "cat \$c/cpuinfo_max_freq > \$c/scaling_max_freq 2>/dev/null; done")
        Log.i(TAG, "performance boost applied")
        return true
    }

    /**
     * Restore the governors captured by [applyPerformance]. No-op if this
     * process never applied the boost (originalGovernors == null), so a bare
     * teardown can never force `walt` onto a governor the user set.
     */
    fun restoreGovernor() {
        val saved = originalGovernors ?: return
        if (!isAvailable()) return
        val list = saved.split(",")
        val sb = StringBuilder("i=0; for c in /sys/devices/system/cpu/cpu*/cpufreq; do ")
        sb.append("case \$i in ")
        list.forEachIndexed { idx, g -> sb.append("$idx) echo $g > \$c/scaling_governor 2>/dev/null;; ") }
        sb.append("esac; i=\$((i+1)); done")
        exec(sb.toString())
        originalGovernors = null
        Log.i(TAG, "governor restored")
    }
}
