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
    private const val IE_ZONES_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings\\Zones"
    private const val IE_NEW_WINDOWS_KEY = "HKCU\\Software\\Microsoft\\Internet Explorer\\New Windows"

    /** IE zone security values set to 0 (allow/enable) for the lowest preset. */
    private val IE_LOW_ZONE_VALUES = listOf(
        "1200", "1201", "1400", "1402", "1405", "1406", "1407",
        "1601", "1604", "1605", "1606", "1607", "1608", "1609", "1610",
        "1800", "1801", "1802", "1803", "1804", "1805", "1806", "1807", "1808",
        "1A00", "1A02", "1A03", "1A04", "1A05", "1A06",
        "1C00", "2000", "2001", "2004", "2005",
        "2100", "2101", "2102", "2103",
        "2200", "2201", "2300", "2400", "2500", "2600", "2700", "2702", "2703",
    )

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

    /** Re-applies Qodroid's IE policies/security/watcher after IE files were imported. */
    fun applyInternetExplorerCustomizations(context: Context): CustomFeatureResult =
        finishInternetExplorerLoad(context)

    private fun finishInternetExplorerLoad(context: Context): CustomFeatureResult {
        if (!internetExplorerInstalled(context)) {
            return CustomFeatureResult(false, context.getString(R.string.pocketnt_custom_no_image))
        }
        if (!PocketNTBridge.isSessionRunning(context)) {
            neutralizeEdgeConsumerSiteList(context)
        }
        val policyOk = applyEdgeIePolicies(context)
        val securityOk = applyInternetExplorerSecurity(context)
        val watchOk = applyEdgeIeWatcher(context)
        return if (policyOk && securityOk && watchOk) {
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
     * Hosts that must open in Microsoft Edge (Chromium) even when a link to
     * them is clicked inside an IE-mode page. Seetong camera login pages link
     * their ActiveX plugin installer with target="_blank"; leaving that
     * navigation in IE mode opens a short-lived IE window that never
     * downloads, while Edge's own download manager saves the file normally.
     */
    private val EDGE_OPEN_SITES = listOf("update.seetong.com")

    /**
     * Writes the Enterprise Mode site list used by Edge IE mode. It is applied
     * as the InternetExplorerIntegrationSiteList policy so plugin-download
     * links opened from an IE-mode camera page are handled by Edge instead of
     * an IE-mode popup window.
     */
    private fun writeEdgeIeSiteList(context: Context): Boolean {
        val root = File(context.filesDir, "rootfs")
        val file = File(root, "Windows/System32/qodroid-ie-sites.xml")
        val content = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n")
            append("<site-list version=\"205\">\r\n")
            append("  <created-by>Qodroid</created-by>\r\n")
            for (host in EDGE_OPEN_SITES) {
                append("  <site url=\"$host\">\r\n")
                append("    <open-in>MSEdge</open-in>\r\n")
                append("  </site>\r\n")
            }
            append("</site-list>\r\n")
        }
        return runCatching {
            file.parentFile?.mkdirs()
            file.writeText(content)
        }.isSuccess
    }

    /**
     * Makes Edge show its "Reload in Internet Explorer mode" toolbar button
     * and puts local legacy camera hosts in IE mode via a site list, while
     * keeping unconfigured sites (and downloads they start) in Edge.
     * Inside a live Windows session the policies are written by reg.exe right
     * away; otherwise a one-shot headless reg.exe runs against the rootfs so
     * the next Win Desktop start picks them up.
     */
    private fun applyEdgeIePolicies(context: Context): Boolean {
        val policies = listOf(
            // Enables IE mode itself; Edge ignores the toolbar button/reload
            // policies below while this is unset (or set to off).
            "InternetExplorerIntegrationLevel",
            "InternetExplorerModeToolbarButtonEnabled",
            "InternetExplorerIntegrationReloadInIEModeAllowed",
            // Allow pop-ups in Edge/IE mode (DefaultPopupsSetting: 1 = Allow, 2 = Block).
            "DefaultPopupsSetting",
        )
        val listOk = writeEdgeIeSiteList(context) &&
            runRegAdd(
                context,
                EDGE_POLICY_KEY,
                "InternetExplorerIntegrationSiteList",
                "REG_SZ",
                "file:///C:/Windows/System32/qodroid-ie-sites.xml",
            ) &&
            runRegAdd(context, EDGE_POLICY_KEY, "InternetExplorerIntegrationSiteRedirect", "REG_DWORD", "0")
        return listOk && policies.all { name ->
            runRegAdd(context, EDGE_POLICY_KEY, name, "REG_DWORD", "1")
        }
    }

    /**
     * Sets every Internet Explorer security zone (My Computer, Local intranet,
     * Trusted sites, Internet, Restricted sites) to the lowest preset and turns
     * off IE's pop-up blocker, so legacy IE-mode pages can download/run their
     * ActiveX controls and open pop-up windows without prompting. Written as
     * one .reg import (a single guest reg.exe run instead of hundreds).
     */
    private fun applyInternetExplorerSecurity(context: Context): Boolean {
        val root = File(context.filesDir, "rootfs")
        val regFile = File(root, "Windows/System32/qodroid-ie-low.reg")
        val content = buildString {
            append("Windows Registry Editor Version 5.00\r\n\r\n")
            for (zone in 0..4) {
                append("[$IE_ZONES_KEY\\$zone]\r\n")
                append("\"CurrentLevel\"=dword:00011000\r\n")
                for (value in IE_LOW_ZONE_VALUES) {
                    append("\"$value\"=dword:00000000\r\n")
                }
                append("\r\n")
            }
            append("[$IE_NEW_WINDOWS_KEY]\r\n")
            append("\"PopupMgr\"=\"no\"\r\n")
            append("\r\n")
            // Unsigned/unknown-publisher downloads (e.g. legacy camera ActiveX
            // IPCConfig.exe) otherwise hit "Windows has blocked this software
            // because the publisher cannot be verified" even with low zones.
            append("[HKCU\\Software\\Microsoft\\Internet Explorer\\Download]\r\n")
            append("\"CheckExeSignatures\"=\"no\"\r\n")
            append("\"RunInvalidSignatures\"=dword:00000001\r\n")
        }
        val wrote = runCatching {
            regFile.parentFile?.mkdirs()
            regFile.writeText(content)
        }.isSuccess
        if (!wrote) return false
        return runRegImport(context, "C:\\Windows\\System32\\qodroid-ie-low.reg")
    }

    private fun runRegImport(context: Context, guestPath: String): Boolean {
        if (PocketNTBridge.isSessionRunning(context)) {
            return PocketNTBridge.runInActiveSession("reg.exe\timport\t$guestPath")
        }
        val binary = File(context.applicationInfo.nativeLibraryDir, "libpocketnt.so")
        if (!binary.isFile) return false
        val root = File(context.filesDir, "rootfs")
        val log = File(context.cacheDir, "edge-ie-policy.log")
        val process = runCatching {
            ProcessBuilder(
                binary.absolutePath,
                "--no-host-root",
                "--root", root.absolutePath,
                "--no-console",
                "--log", log.absolutePath,
                "reg.exe", "import", guestPath,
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
        return process.exitValue() == 0
    }

    /**
     * Edge IE mode hosts its tab in a separate top-level window while disabling
     * the main Edge window. On PocketNT the disabled main window can stay in
     * front / keep foreground, so clicks and keys never reach the IE window.
     * Ship a tiny watcher and register it for Windows logon to bring that IE
     * window back to the front whenever the foreground window is disabled.
     */
    private fun applyEdgeIeWatcher(context: Context): Boolean {
        val ok = runRegAdd(
            context,
            "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
            "QodroidEdgeIeWatch",
            "REG_SZ",
            "C:\\Windows\\System32\\pntiewatch.exe",
        )
        if (ok && PocketNTBridge.isSessionRunning(context)) {
            PocketNTBridge.runInActiveSession("C:\\Windows\\System32\\pntiewatch.exe")
        }
        return ok
    }

    private fun runRegAdd(context: Context, key: String, name: String, type: String, data: String): Boolean {
        if (PocketNTBridge.isSessionRunning(context)) {
            val line = "reg.exe\tadd\t$key\t/v\t$name\t/t\t$type\t/d\t$data\t/f"
            return PocketNTBridge.runInActiveSession(line)
        }
        val binary = File(context.applicationInfo.nativeLibraryDir, "libpocketnt.so")
        if (!binary.isFile) return false
        val root = File(context.filesDir, "rootfs")
        val log = File(context.cacheDir, "edge-ie-policy.log")
        val process = runCatching {
            ProcessBuilder(
                binary.absolutePath,
                "--no-host-root",
                "--root", root.absolutePath,
                "--no-console",
                "--log", log.absolutePath,
                "reg.exe", "add", key,
                "/v", name, "/t", type, "/d", data, "/f",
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
        return process.exitValue() == 0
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
        startEdgeIeWatcherWhenSessionReady(context)
    }

    /**
     * PocketNT does not execute Windows' per-user Run keys at logon, so the
     * Edge IE-mode watcher registered by [applyEdgeIeWatcher] must also be
     * launched from the app once the guest session/socket is up. Starting it
     * from the activity-launch path covers every fresh Windows session, even
     * when the user did not tap "Load Internet Explorer" again.
     */
    private fun startEdgeIeWatcherWhenSessionReady(context: Context) {
        val app = context.applicationContext
        val thread = Thread({
            val deadline = System.currentTimeMillis() + 60_000L
            while (System.currentTimeMillis() < deadline) {
                val helper = File(app.filesDir, "rootfs/Windows/System32/pntiewatch.exe")
                if (PocketNTBridge.isSessionRunning(app) && helper.isFile) {
                    if (PocketNTBridge.runInActiveSession("C:\\Windows\\System32\\pntiewatch.exe")) return@Thread
                }
                try {
                    Thread.sleep(250L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }, "pocketnt-iewatch")
        thread.isDaemon = true
        thread.start()
    }
}
