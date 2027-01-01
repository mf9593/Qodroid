package com.pxkf.qodroid.pocketnt

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.system.Os
import android.system.OsConstants
import android.widget.Toast
import com.pocketnt.app.PocketNTBridge
import com.pxkf.qodroid.R
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Bridge between Qodroid and the embedded PocketNT library (com.pocketnt.app).
 *
 * PocketNT runs ARM64 Windows executables directly on Android through a
 * user-mode NT kernel — no full VM and no Windows disk image boot. Its native
 * binaries and Java UI live in the :pocketnt library module; this helper only
 * checks the hard requirements and starts PocketNT's MainActivity explicitly.
 */
object PocketNTHost {
    private const val MAIN_ACTIVITY = "com.pocketnt.app.MainActivity"
    private const val IMAGE_DIR = "Download/PocketNT"
    private const val EDGE_POLICY_KEY = "HKLM\\SOFTWARE\\Policies\\Microsoft\\Edge"

    /** Kernel page size from sysconf, or -1 when sysconf fails. */
    fun pageSize(): Long = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(-1L)

    private fun isArm64(): Boolean = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }

    /** Null when this device can run PocketNT, otherwise a user-facing reason. */
    fun unsupportedReason(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return context.getString(R.string.pocketnt_unsupported_android)
        }
        if (!isArm64()) {
            return context.getString(R.string.pocketnt_unsupported_arch)
        }
        val page = pageSize()
        if (page != 4096L) {
            return context.getString(
                R.string.pocketnt_unsupported_page,
                if (page > 0) page / 1024 else -1,
            )
        }
        val binary = File(context.applicationInfo.nativeLibraryDir, "libpocketnt.so")
        if (!binary.isFile) {
            return context.getString(R.string.pocketnt_unsupported_missing)
        }
        return null
    }

    /** Whether the embedded PocketNT already unpacked its Windows rootfs. */
    fun rootfsInstalled(context: Context): Boolean =
        File(context.filesDir, "rootfs/Windows/System32/ntdll.dll").isFile

    /** Windows 11 ARM64 images already on the phone that PocketNT can reuse. */
    fun existingImages(): List<File> {
        val dir = File(Environment.getExternalStorageDirectory(), IMAGE_DIR)
        val files = runCatching { dir.listFiles() }.getOrNull() ?: return emptyList()
        val wanted = setOf("esd", "iso", "wim")
        return files
            .filter { it.isFile && it.extension.lowercase() in wanted }
            .sortedBy { it.name.lowercase() }
    }

    /** Result of loading an optional customization into the existing rootfs. */
    data class CustomFeatureResult(val ok: Boolean, val detail: String? = null)

    /** Whether Edge's classic IE host was loaded into the PocketNT rootfs. */
    fun internetExplorerInstalled(context: Context): Boolean {
        val root = File(context.filesDir, "rootfs")
        return File(root, "Program Files (x86)/Internet Explorer/iexplore.exe").isFile &&
            File(root, "Program Files/Internet Explorer/iexplore.exe").isFile
    }

    /**
     * Adds Internet Explorer (needed by Edge's IE mode) to an already installed
     * PocketNT rootfs by copying the optional files out of the Windows image on
     * the phone. The native setup helper verifies the image is the same Windows
     * build as the rootfs and skips files already present, so desktop data is
     * left untouched and the action can safely be retried.
     */
    fun loadInternetExplorer(context: Context): CustomFeatureResult {
        if (!rootfsInstalled(context)) {
            return CustomFeatureResult(false, context.getString(R.string.pocketnt_custom_need_rootfs))
        }
        val root = File(context.filesDir, "rootfs")
        val images = existingImages()
        if (images.isEmpty()) {
            return CustomFeatureResult(false, context.getString(R.string.pocketnt_custom_no_image))
        }
        var lastError: String? = null
        for (image in images) {
            val edition = findArm64ProfessionalEdition(context, image) ?: continue
            val (code, output) = runSetupTool(
                context, "add", image.absolutePath, edition, root.absolutePath, "ie", root.absolutePath,
            )
            if (code == 0 && output.lineSequence().any { it.trim() == "ok" }) {
                return finishInternetExplorerLoad(context)
            }
            lastError = output.lineSequence()
                .lastOrNull { it.startsWith("error ") }
                ?.removePrefix("error ")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: output.trim().takeLast(240).takeIf { it.isNotEmpty() }
        }
        if (internetExplorerInstalled(context)) return finishInternetExplorerLoad(context)
        return CustomFeatureResult(false, lastError ?: context.getString(R.string.pocketnt_custom_no_image))
    }

    private fun finishInternetExplorerLoad(context: Context): CustomFeatureResult {
        if (!internetExplorerInstalled(context)) {
            return CustomFeatureResult(false, context.getString(R.string.pocketnt_custom_no_image))
        }
        if (!PocketNTBridge.isSessionRunning(context)) {
            neutralizeEdgeConsumerSiteList(context)
        }
        val policyOk = applyEdgeIePolicies(context)
        return if (policyOk) {
            CustomFeatureResult(true)
        } else {
            CustomFeatureResult(true, context.getString(R.string.pocketnt_custom_ie_policy_fail))
        }
    }

    /**
     * Edge downloads a Microsoft consumer site list into Default/SiteList.xml
     * that lists baidu.com as NEUTRAL/Edge and overrides the user's local
     * "open in IE mode" entry. A directory at that cache path prevents the
     * refresh from replacing the user's own list, so the local IE-mode entry
     * is honored. Only called while no Windows session is running.
     */
    private fun neutralizeEdgeConsumerSiteList(context: Context) {
        val profile = File(
            context.filesDir,
            "rootfs/Users/user/AppData/Local/Microsoft/Edge/User Data/Default",
        )
        runCatching {
            val xmlCache = File(profile, "SiteList.xml")
            if (xmlCache.isFile) xmlCache.delete()
            if (!xmlCache.exists()) xmlCache.mkdirs()
            // Edge 158 also keeps a parsed copy under DualEngine; an empty
            // object lets the user's local IE-mode list win over Microsoft's
            // consumer list (which marks baidu.com as always-open-in-Edge).
            val parsed = File(profile, "DualEngine/SiteList-Consumer.json")
            parsed.parentFile?.mkdirs()
            if (!parsed.isDirectory) parsed.writeText("{}")
        }
    }

    /**
     * Makes Edge show its "Reload in Internet Explorer mode" toolbar button.
     * Inside a live Windows session the policies are written by reg.exe right
     * away; otherwise a one-shot headless reg.exe runs against the rootfs so
     * the next Win Desktop start picks them up.
     */
    private fun applyEdgeIePolicies(context: Context): Boolean {
        val policies = listOf(
            "InternetExplorerModeToolbarButtonEnabled",
            "InternetExplorerIntegrationReloadInIEModeAllowed",
        )
        if (PocketNTBridge.isSessionRunning(context)) {
            return policies.all { name ->
                val line = "reg.exe\tadd\t$EDGE_POLICY_KEY\t/v\t$name\t/t\tREG_DWORD\t/d\t1\t/f"
                PocketNTBridge.runInActiveSession(line)
            }
        }
        val binary = File(context.applicationInfo.nativeLibraryDir, "libpocketnt.so")
        if (!binary.isFile) return false
        val root = File(context.filesDir, "rootfs")
        val log = File(context.cacheDir, "edge-ie-policy.log")
        for (name in policies) {
            val process = runCatching {
                ProcessBuilder(
                    binary.absolutePath,
                    "--no-host-root",
                    "--root", root.absolutePath,
                    "--no-console",
                    "--log", log.absolutePath,
                    "reg.exe", "add", EDGE_POLICY_KEY,
                    "/v", name, "/t", "REG_DWORD", "/d", "1", "/f",
                )
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
                    .start()
            }.getOrNull() ?: return false
            val finished = runCatching { process.waitFor(60, TimeUnit.SECONDS) }.getOrDefault(false)
            if (!finished) {
                process.destroyForcibly()
                return false
            }
            if (process.exitValue() != 0) return false
        }
        return true
    }

    private fun setupTool(context: Context): File =
        File(context.applicationInfo.nativeLibraryDir, "libpntsetup.so")

    private fun runSetupTool(context: Context, vararg args: String): Pair<Int, String> {
        val tool = setupTool(context)
        if (!tool.isFile) return -1 to context.getString(R.string.pocketnt_unsupported_missing)
        return runCatching {
            val process = ProcessBuilder(listOf(tool.absolutePath) + args)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor() to output
        }.getOrElse { e ->
            -1 to (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun findArm64ProfessionalEdition(context: Context, image: File): String? {
        val (code, output) = runSetupTool(context, "list", image.absolutePath)
        if (code != 0) return null
        return output.lineSequence()
            .map { it.split('\t') }
            .firstOrNull { fields ->
                fields.size >= 7 &&
                    fields[1] == "Professional" &&
                    fields[6] == "Client" &&
                    fields[4] == "12"
            }
            ?.get(0)
    }

    /** Starts PocketNT's setup/desktop activity, explaining why if the device cannot run it. */
    fun launch(context: Context) = start(context, setup = false)

    /** Opens PocketNT directly on its Windows-image setup page so the user can
     *  choose/replace the official ESD (and reinstall the rootfs if present). */
    fun launchSetup(context: Context) = start(context, setup = true)

    private fun start(context: Context, setup: Boolean) {
        val reason = unsupportedReason(context)
        if (reason != null) {
            Toast.makeText(context, reason, Toast.LENGTH_LONG).show()
            return
        }
        val intent = Intent().setClassName(context.packageName, MAIN_ACTIVITY)
        if (setup) intent.putExtra("setup", true)
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, R.string.pocketnt_unsupported_missing, Toast.LENGTH_LONG).show()
        }
    }
}
