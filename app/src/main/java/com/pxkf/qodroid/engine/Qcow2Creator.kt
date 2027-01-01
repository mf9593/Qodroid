package com.pxkf.qodroid.engine

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Creates a minimal, spec-valid blank **qcow2 version 3** image without
 * shipping `qemu-img`.
 *
 * Why hand-rolled: `qemu-img` is not packaged in the APK and the Docker
 * pipeline that cross-builds QEMU is not runnable on-device, so creating a
 * qcow2 from scratch is the only option. A *blank* image only needs four
 * 64 KB clusters — header, L1 table, refcount table, refcount block — every
 * one of them mostly zeros, which the qcow2 v3 spec treats as "absent".
 * `RandomAccessFile.setLength` extends the file to four clusters; the data
 * clusters a real guest writes are allocated lazily by QEMU later.
 *
 * Layout produced (all big-endian, [CLUSTER_BITS]=16 → 64 KB clusters):
 * ```
 * cluster 0: header (112 bytes) + zero pad
 * cluster 1: L1 table (l1Size * 8 bytes, all zero — no L2 tables yet)
 * cluster 2: refcount table (entry 0 → cluster 3, rest zero)
 * cluster 3: refcount block (entries 0..3 = 1, rest zero)
 * ```
 * Each entry covers a 512 MB span, so [l1Size] scales with the requested size.
 */
object Qcow2Creator {

    private const val MAGIC = 0x514649fb            // "QFI\xfb"
    private const val VERSION = 3
    private const val CLUSTER_BITS = 16
    private const val CLUSTER_SIZE = 1 shl CLUSTER_BITS   // 65536
    private const val HEADER_LENGTH = 112
    private const val REFCOUNT_ORDER = 4                  // 2-byte refcount entries
    private const val REFCOUNT_TABLE_CLUSTERS = 1

    /**
     * Hard ceiling: the whole L1 table lives in ONE 64 KB cluster (8 bytes per
     * entry -> 8192 entries -> 8192 x 512 MB = 4096 GB). Beyond that the L1
     * write would run past the cluster into the refcount table and produce a
     * corrupt image. The UI only offers <= 512 GB, but guard the invariant for
     * any future caller instead of silently writing a broken file.
     */
    private const val MAX_SIZE_GB = 4096

    /** Creates a blank qcow2 v3 image of [sizeGb] GB at [path], returns its absolute path. */
    fun create(path: String, sizeGb: Int): String {
        require(sizeGb in 1..MAX_SIZE_GB) {
            "qcow2 size ${sizeGb}GB out of range (1..${MAX_SIZE_GB}GB)"
        }
        val file = File(path)
        file.parentFile?.mkdirs()

        val sizeBytes = sizeGb.toLong() * 1024 * 1024 * 1024
        // One L1 entry covers cluster_size * (cluster_size / 8) = 512 MB.
        val l1Size = ceilDiv(sizeBytes, 512L * 1024 * 1024).toInt().coerceAtLeast(1)

        val l1Offset = 1L * CLUSTER_SIZE
        val refcountTableOffset = 2L * CLUSTER_SIZE
        val refcountBlockOffset = 3L * CLUSTER_SIZE
        val totalClusters = 4L

        RandomAccessFile(file, "rw").use { raf ->
            // Big-endian: the qcow2 spec is network byte order throughout.
            val header = ByteBuffer.allocate(CLUSTER_SIZE).order(ByteOrder.BIG_ENDIAN)
            header.putInt(MAGIC)
            header.putInt(VERSION)
            header.putLong(0L)                    // backing_file_offset
            header.putInt(0)                      // backing_file_size
            header.putInt(CLUSTER_BITS)
            header.putLong(sizeBytes)             // virtual size
            header.putInt(0)                      // crypt_method
            header.putInt(l1Size)                 // l1_size
            header.putLong(l1Offset)              // l1_table_offset
            header.putLong(refcountTableOffset)   // refcount_table_offset
            header.putInt(REFCOUNT_TABLE_CLUSTERS)
            header.putInt(0)                      // nb_snapshots
            header.putLong(0L)                    // snapshots_offset
            header.putLong(0L)                    // incompatible_features
            header.putLong(0L)                    // compatible_features
            header.putLong(0L)                    // autoclear_features
            header.putInt(REFCOUNT_ORDER)
            header.putInt(HEADER_LENGTH)
            // Rest of cluster 0 stays zero (padding + v3 additional fields).
            raf.write(header.array())

            // cluster 1: L1 table — all zeros (no L2 tables allocated yet).
            raf.write(ByteArray(CLUSTER_SIZE))

            // cluster 2: refcount table — point entry 0 at the refcount block.
            val refTable = ByteBuffer.allocate(CLUSTER_SIZE).order(ByteOrder.BIG_ENDIAN)
            refTable.putLong(refcountBlockOffset)
            raf.write(refTable.array())

            // cluster 3: refcount block — mark clusters 0..3 as used (refcount 1).
            val refBlock = ByteBuffer.allocate(CLUSTER_SIZE).order(ByteOrder.BIG_ENDIAN)
            for (i in 0 until totalClusters) refBlock.putShort(1)
            raf.write(refBlock.array())

            // Sparse-extend so the guest sees a full-size (but unbacked) disk;
            // QEMU allocates real data clusters on write.
            raf.setLength(totalClusters * CLUSTER_SIZE)
        }
        return file.absolutePath
    }

    private fun ceilDiv(a: Long, b: Long): Long = (a + b - 1) / b

    /**
     * Reads the **virtual size in GB** of a disk image file. For qcow2 that is
     * the header `size` field (offset 24, big-endian) - the size the guest
     * sees, independent of how much of the file is actually allocated. For
     * raw images it is the file length. Returns null when [path] is blank,
     * missing, or unreadable, so callers can fall back to a configured value.
     */
    fun readSizeGb(path: String): Int? {
        if (path.isBlank()) return null
        val file = File(path)
        if (!file.exists()) return null
        return try {
            val len = file.length()
            if (len < 8) return null
            RandomAccessFile(file, "r").use { raf ->
                val magic = raf.readInt()
                val bytes = if (magic == MAGIC) {
                    raf.seek(24)
                    raf.readLong()
                } else {
                    len
                }
                (bytes / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(1)
            }
        } catch (e: Exception) {
            null
        }
    }
}
