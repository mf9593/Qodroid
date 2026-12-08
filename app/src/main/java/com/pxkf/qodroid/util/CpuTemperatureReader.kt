package com.pxkf.qodroid.util

import java.io.File

/**
 * Reads the hottest CPU-core temperature from the kernel thermal zones.
 *
 * No root, no hidden API, no permission: on Android the per-sensor
 * per-sensor temp files under /sys/class/thermal are world-readable (millidegrees
 * Celsius), and `type` tells us which zones belong to the CPU. Qualcomm devices
 * expose many per-core zones (`cpu-0-*`, `cpullc-*`, `tsens*`); taking the maximum
 * gives the core the user actually cares about — the hotspot that triggers
 * thermal throttling and lowers sustained VM performance.
 *
 * Returns [Float.MIN_VALUE] when no CPU sensor is readable, so callers can show
 * "unknown" instead of pretending everything is fine.
 */
object CpuTemperatureReader {
    private val thermalRoot = File("/sys/class/thermal")

    fun readCpuTemperatureC(): Float {
        val zones = thermalRoot.listFiles { f ->
            f.isDirectory && f.name.startsWith("thermal_zone")
        } ?: return Float.MIN_VALUE

        var hottest = Float.MIN_VALUE
        for (zone in zones) {
            val type = runCatching { File(zone, "type").readText().trim().lowercase() }
                .getOrDefault("")
            // CPU sensors: "cpu-0-*", "cpullc-*", "tsens_tz_sensor*", or a plain
            // "cpu"/"soc" label. Skip GPU/battery/skin/modem zones on purpose.
            // "cpu-hw-trip-*" (and *bcl*) are fixed THRESHOLDS, not live sensor
            // readings — including them would pin the readout at the trip value.
            val isCpu = (type.contains("cpu") || type.startsWith("tsens")) &&
                !type.contains("trip") && !type.contains("bcl")
            if (!isCpu) continue

            val raw = runCatching { File(zone, "temp").readText().trim().toLongOrNull() }
                .getOrNull() ?: continue
            val celsius = if (raw > 10_000) raw / 1000f else raw.toFloat()
            if (celsius in 0f..150f && celsius > hottest) hottest = celsius
        }
        return hottest
    }
}
