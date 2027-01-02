package com.pxkf.qodroid.pocketnt

import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Selective backup of the PocketNT (Win desktop) data that users care about
 * keeping across a Windows reset/reinstall, without copying the multi-GB
 * Windows system directory.
 *
 * Included:
 *  - user folder (Desktop/Documents/Downloads/Pictures/Music/Videos/AppData,
 *    minus temporary/cache directories)
 *  - Program Files, Program Files (x86), ProgramData
 *  - registry hives under Windows/System32/config and the user's NTUSER.DAT
 *    (NTUSER.DAT is already inside Users/user) plus small installer staging dirs
 *
 * Excluded: Windows system files/binaries, WinSxS, and cache/temp directories.
 */
object PocketNTBackup {
    const val DIR_NAME = "Qodroid"
    const val PREFIX = "win-desktop-backup-"
    const val SUFFIX = ".tar.gz"
    const val IE_PREFIX = "qodroid-ie-backup-"
    const val IE_SUFFIX = ".tar.gz"

    val IE_INCLUDED_ROOTS = listOf(
        "Program Files/Internet Explorer",
        "Program Files (x86)/Internet Explorer",
    )

    val INCLUDED_ROOTS = listOf(
        "Users/user",
        "Program Files",
        "Program Files (x86)",
        "ProgramData",
        "Windows/Downloaded Program Files",
        "Windows/Installer",
    )

    val REGISTRY_HIVES = listOf(
        "Windows/System32/config/SOFTWARE",
        "Windows/System32/config/SYSTEM",
        "Windows/System32/config/SAM",
        "Windows/System32/config/SECURITY",
        "Windows/System32/config/DEFAULT",
        "Windows/System32/config/POCKETNT.JOURNAL",
    )

    val EXCLUDES = listOf(
        "Users/user/AppData/Local/Temp",
        "Users/user/AppData/Local/Microsoft/Windows/INetCache",
        "Users/user/AppData/Local/Microsoft/Windows/Temporary Internet Files",
        "Users/user/AppData/Local/Microsoft/Windows/WebCache",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/Default/Cache",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/Default/Code Cache",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/Default/GPUCache",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/Default/DawnGraphiteCache",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/Default/DawnWebGPUCache",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/Default/Service Worker",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/Default/Crashpad",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/Crashpad",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/GrShaderCache",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/ShaderCache",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/Grash",
        // Edge/EdgeWebView are part of the base Windows image and account for
        // ~1.1 GB; a selective data backup does not need to copy them.
        "Program Files (x86)/Microsoft/Edge",
        "Program Files (x86)/Microsoft/EdgeWebView",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/component_crx_cache",
        "Users/user/AppData/Local/Microsoft/Edge/User Data/extensions_crx_cache",
    )

    val RESTORE_ALLOWED_PREFIXES = INCLUDED_ROOTS + REGISTRY_HIVES.map { it.substringBeforeLast('/') + "/" }

    fun rootfs(context: android.content.Context): File = File(context.filesDir, "rootfs")

    fun backupDir(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        DIR_NAME,
    )

    fun isIeBackup(file: File): Boolean =
        file.isFile && file.name.startsWith(IE_PREFIX) && file.name.endsWith(IE_SUFFIX)

    fun listBackups(): List<File> {
        val dir = backupDir()
        val files = dir.listFiles { file ->
            file.isFile && (
                (file.name.startsWith(PREFIX) && file.name.endsWith(SUFFIX)) ||
                    (file.name.startsWith(IE_PREFIX) && file.name.endsWith(IE_SUFFIX))
                )
        } ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }
    }

    fun newBackupFile(): File {
        val dir = backupDir().apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var candidate = File(dir, "$PREFIX$stamp$SUFFIX")
        var n = 2
        while (candidate.exists()) {
            candidate = File(dir, "$PREFIX$stamp-$n$SUFFIX")
            n++
        }
        return candidate
    }

    fun newIeBackupFile(): File {
        val dir = backupDir().apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var candidate = File(dir, "$IE_PREFIX$stamp$IE_SUFFIX")
        var n = 2
        while (candidate.exists()) {
            candidate = File(dir, "$IE_PREFIX$stamp-$n$IE_SUFFIX")
            n++
        }
        return candidate
    }

    /** Existing paths to feed to tar, relative to rootfs. */
    fun existingIncludes(root: File): List<String> =
        (INCLUDED_ROOTS + REGISTRY_HIVES).filter { File(root, it).exists() }

    /** Existing Internet Explorer roots to feed to tar, relative to rootfs. */
    fun existingIeIncludes(root: File): List<String> =
        IE_INCLUDED_ROOTS.filter { File(root, it).exists() }
}
