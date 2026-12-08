package com.pxkf.qodroid.util

import android.util.Log
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Ensures the persistent `storage.img` (the writable ext4 overlay upper layer)
 * exists under [dir] and is at least [storageSizeGb] GB, growing it in place when
 * needed. Shared by both the QEMU and AVF backends.
 *
 * This replaces two copies that had DIVERGED, which is the #1 source of bugs in
 * this repo:
 *  - the QEMU copy clamped the size to >=1 GB but SWALLOWED create failures,
 *    returning a (possibly 0-byte) path that `buildCommand` then fed to QEMU as
 *    `drive1` -> an opaque early-boot stop with no clear cause; the AVF copy
 *  - threw a clear IOException on create failure but did NOT clamp a 0 GB request.
 *
 * Unified semantics for both: clamp the request to >=1 GB, throw a clear
 * [IOException] on create failure (after deleting the partial file) so the
 * caller's `start()` surfaces it as `VmState.Error`, and NEVER shrink (the ext4
 * filesystem inside would be truncated past its last block and become
 * unrecoverable).
 *
 * qemu-img is not packaged in the APK, so sizing uses
 * [RandomAccessFile.setLength], which keeps the file sparse on f2fs/ext4.
 */
object StorageImage {
    private const val TAG = "StorageImage"

    fun ensure(dir: File, storageSizeGb: Int): File {
        val path = File(dir, "storage.img")
        val desiredBytes = storageSizeGb.coerceAtLeast(1).toLong() * 1024L * 1024L * 1024L
        if (path.exists()) {
            val current = path.length()
            when {
                // NEVER delete on mismatch: storage.img is the persistent overlay
                // holding all guest data. Grow in place when the desired size is
                // LARGER than the current file (the guest's resize2fs claims the
                // extra space on next boot); keep as-is when the desired size is
                // SMALLER, because shrinking would corrupt the filesystem.
                current > desiredBytes -> Log.w(
                    TAG,
                    "storage.img (${current / (1024 * 1024)}MB) larger than requested " +
                        "${storageSizeGb}GB; keeping existing image (shrink would corrupt the filesystem)",
                )
                current < desiredBytes -> runCatching {
                    RandomAccessFile(path, "rw").use { it.setLength(desiredBytes) }
                }.onSuccess {
                    Log.i(
                        TAG,
                        "storage.img grown ${current / (1024 * 1024)}MB -> ${storageSizeGb}GB " +
                            "(guest resize2fs on next boot)",
                    )
                }.onFailure { Log.e(TAG, "Failed to grow storage.img", it) }
            }
            return path
        }
        try {
            RandomAccessFile(path, "rw").use { it.setLength(desiredBytes) }
            Log.i(TAG, "Created storage.img (${storageSizeGb}GB sparse)")
        } catch (e: Exception) {
            // Don't swallow + boot a 0-byte image into an opaque early-boot stop.
            // Delete the partial file and rethrow so start()'s catch surfaces a
            // clear storage error.
            Log.e(TAG, "Failed to create storage.img", e)
            runCatching { path.delete() }
            throw IOException("Couldn't create the $storageSizeGb GB VM disk image: ${e.message}", e)
        }
        return path
    }
}
