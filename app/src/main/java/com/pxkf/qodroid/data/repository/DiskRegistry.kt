/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.data.repository

import org.json.JSONArray
import org.json.JSONObject

/**
 * A disk image the user registered in the disk library.
 *
 * Persisted as a JSON array under one DataStore key: the list is short and
 * only ever rewritten whole, so a schema'd JSON blob beats a database here.
 *
 * [path] is always the *current* location. Copying an image into internal
 * storage rewrites that entry in place instead of adding a second one, which
 * keeps "which one is the real disk" unambiguous.
 */
data class RegisteredDisk(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val kind: Kind,
) {
    enum class Kind(val wire: String) {
        QCOW2("qcow2"),
        RAW("raw"),
        ISO("iso"),
        VMDK("vmdk"),
        VDI("vdi"),
        VHDX("vhdx"),
        VHD("vhd"),
        ;

        /** ISOs stay where they are: they are read-only CD images and copying
         *  a multi-GB ISO into internal storage buys nothing. Every disk format
         *  (including the foreign-hypervisor ones) is copyable/convertible. */
        val copyable: Boolean get() = this != ISO

        companion object {
            fun of(path: String): Kind = when {
                path.endsWith(".iso", ignoreCase = true) -> ISO
                path.endsWith(".qcow2", ignoreCase = true) -> QCOW2
                path.endsWith(".vmdk", ignoreCase = true) -> VMDK
                path.endsWith(".vdi", ignoreCase = true) -> VDI
                path.endsWith(".vhdx", ignoreCase = true) -> VHDX
                path.endsWith(".vhd", ignoreCase = true) -> VHD
                // raw, img, and anything unrecognized: qemu-img treats a raw
                // file and a .img the same, so they all land in RAW.
                else -> RAW
            }
        }
    }

    /** True when the image already lives on the app's own storage (fast path). */
    val inInternalStorage: Boolean get() = path.startsWith("/data/")

    companion object {
        const val PREF_KEY = "registered_disks"
    }
}

fun encodeRegisteredDisks(disks: List<RegisteredDisk>): String {
    val arr = JSONArray()
    disks.forEach { disk ->
        arr.put(
            JSONObject().apply {
                put("path", disk.path)
                put("name", disk.name)
                put("size", disk.sizeBytes)
                put("kind", disk.kind.wire)
            }
        )
    }
    return arr.toString()
}

/**
 * Decodes the registry, dropping unusable entries rather than failing the whole
 * list — a stale path from a previous release must never hide the other disks.
 */
fun decodeRegisteredDisks(raw: String?): List<RegisteredDisk> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val path = obj.optString("path").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            RegisteredDisk(
                path = path,
                // Name and kind are derived from the path instead of trusting the
                // stored values: copying an image into app storage rewrites its
                // path to a `.raw` file, and a blob written by an older build
                // only updated `path` — leaving a raw file labeled "qcow2".
                name = path.substringAfterLast('/'),
                sizeBytes = obj.optLong("size"),
                kind = RegisteredDisk.Kind.of(path),
            )
        }
    }.getOrDefault(emptyList())
}
