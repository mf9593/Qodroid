package com.pxkf.qodroid.ui.screens.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pxkf.qodroid.R
import com.pxkf.qodroid.engine.VmMode
import com.pxkf.qodroid.engine.VmState
import com.pxkf.qodroid.pocketnt.PocketNTHost
import com.pxkf.qodroid.ui.components.FloatingNavBarHeight
import com.pxkf.qodroid.ui.components.PodroidAmbientBackground
import com.pxkf.qodroid.ui.components.PodroidTopBar
import com.pxkf.qodroid.ui.components.podroidPressScale
import com.pxkf.qodroid.ui.theme.LocalPodroidDarkTheme
import com.pxkf.qodroid.ui.theme.PodroidTokens
import com.pxkf.qodroid.ui.theme.podroidGlassBorder
import com.pxkf.qodroid.ui.theme.podroidGlassFill
import com.pxkf.qodroid.ui.screens.disklibrary.DiskLibraryScreen
import com.pxkf.qodroid.ui.screens.settings.SettingsScreen
import com.pxkf.qodroid.ui.screens.terminal.DualTerminalScreen
import com.pxkf.qodroid.ui.screens.terminal.TerminalViewModel
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Home pager: three swipeable pages replacing the single Home screen.
 *   0 Home (VM status / start-stop, original logic)
 *   1 Terminal (embedded live terminal)
 *   2 Settings (also hosts About — reference information)
 *
 * The file manager page was removed outright: the Linux filesystem can only be
 * read by running commands in the guest shell, so the page had no meaning in
 * Windows mode and was hard to adapt; the X11 preview covers that need.
 *
 * System back walks back one page instead of exiting the app while a
 * non-home page is showing. The terminal page disables swipe (its TerminalView
 * consumes horizontal gestures) — tabs still switch to it.
 *
 * The host owns the shared top bar (title follows the current tab; settings /
 * status actions stay reachable from every page) and the compact bottom
 * navigation bar. Inner pages run with embedded = true and must not re-pad
 * the status bar.
 */
@OptIn(ExperimentalLayoutApi::class) // HorizontalPager
@Composable
fun HomePagerHost(
    windowSizeClass: WindowSizeClass,
    terminalViewModel: TerminalViewModel,
    onNavigateToAbout: () -> Unit,
    onNavigateToStatus: () -> Unit,
    onNavigateToPortForward: () -> Unit,
    onNavigateToPackageManager: () -> Unit,
    onNavigateToQemuSettings: () -> Unit,
    onNavigateToDiskImageTool: () -> Unit,
    onNavigateToPocketNT: () -> Unit,
    onNavigateToX11: () -> Unit,
    homeViewModel: HomeViewModel,
    pendingPage: Int? = null,
    onPageConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    // Read once here, not inside the pager's page lambda: LocalActivity.current
    // is a composition read and the pager recomposes per page.
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { 4 })
    // Win Desktop (PocketNT) is a mutually exclusive boot profile: when it is
    // selected, the terminal page's desktop jump launches PocketNT instead of
    // the VM's X11 viewer, and the pane itself mirrors PocketNT rather than
    // the Linux / Windows VM panes.
    val pocketntSelected by homeViewModel.pocketntSelected.collectAsStateWithLifecycle()
    val vmMode by homeViewModel.vmMode.collectAsStateWithLifecycle()
    val vmState by terminalViewModel.vmState.collectAsStateWithLifecycle()
    val terminalColorTheme by terminalViewModel.terminalColorTheme.collectAsStateWithLifecycle()
    val terminalBackground = remember(terminalColorTheme) {
        val bg = terminalViewModel.peekThemeColors(terminalColorTheme)?.first
        if (bg != null && bg != 0) Color(bg) else Color.Black
    }
    // Running Linux terminal: chrome (top bar + dock + area around it) dresses
    // in the terminal's own background instead of the app's light/dark canvas.
    val terminalDarkChrome = pagerState.currentPage == PAGE_TERMINAL &&
        !pocketntSelected && vmMode == VmMode.LINUX && vmState is VmState.Running
    var showLogViewer by remember { mutableStateOf(false) }
    // Bumped by the disk page's title-bar cleanup action; DiskLibraryScreen
    // observes it and opens its cleanup sheet.
    var diskCleanupRequest by remember { mutableStateOf(0) }

    // Lift the pager clear of the keyboard. Under edge-to-edge the window does
    // not shrink for the IME — the keyboard is only reported as an inset — so
    // without this the pager keeps its full height and the bottom of the
    // terminal page (its extra-keys row and the last lines of scrollback) stays
    // underneath the keyboard.
    //
    // Only the *difference* is applied. The bottom bar sits below the pager and
    // the keyboard covers that strip as well, so padding by the raw IME height
    // would leave a dead band the height of the bar between the terminal and
    // the keyboard. Subtracting the bar (plus the system gesture inset) lands
    // the pager's content edge exactly on the keyboard's top edge. When the IME
    // is down the inset is 0 and this collapses to no padding at all.
    val density = LocalDensity.current
    val chromeBelowPagerPx = with(density) { FloatingNavBarHeight.roundToPx() } +
        WindowInsets.navigationBars.getBottom(density)
    val imeLift = with(density) {
        (WindowInsets.ime.getBottom(density) - chromeBelowPagerPx).coerceAtLeast(0).toDp()
    }

    fun checkStorageAccess(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager()
        } else {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    // Re-read the OS grant on every resume so returning from the system
    // all-files-access screen (or a runtime permission dialog) refreshes the
    // script library / file manager pages immediately.
    var hasStorageAccess by remember { mutableStateOf(checkStorageAccess()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasStorageAccess = checkStorageAccess()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* result handled on next composition via hasStorageAccess refresh */ }

    fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ),
                )
            }
        } else {
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    // System back steps the pager back one page; page 0 behaves normally.
    BackHandler(enabled = pagerState.currentPage > 0) {
        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
    }

    // A pushed destination (X11) can ask to come back to a specific page. Runs
    // after the pager is laid out — scrolling before that is a no-op on the
    // initial composition and silently drops the request.
    LaunchedEffect(pendingPage) {
        val page = pendingPage ?: return@LaunchedEffect
        pagerState.scrollToPage(page)
        onPageConsumed()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(if (terminalDarkChrome) terminalBackground else MaterialTheme.colorScheme.background),
    ) {
        if (!terminalDarkChrome) PodroidAmbientBackground(Modifier.matchParentSize())
        Column(
            Modifier
                .fillMaxSize(),
        ) {
        // Shared top bar: PodroidTopBar keeps its default window insets so the
        // status bar is padded once by the bar itself (content below it is not
        // double-padded because inner pages run with embedded = true). The title
        // follows the current page and settings/status actions stay reachable.
        PodroidTopBar(
            title = stringResource(pageTitleRes[pagerState.currentPage]),
            forceDark = terminalDarkChrome,
            actions = {
                // Terminal-only actions, merged into the shared bar and shown
                // only on the terminal page. They used to be a separate row
                // pinned above the pane, which cost a whole strip of content
                // height and duplicated the bar's own background. Page-specific
                // actions go first so the always-present global ones (status,
                // settings) stay rightmost.
                if (pagerState.currentPage == PAGE_TERMINAL) {
                    IconButton(onClick = { terminalViewModel.openServerSheet() }) {
                        Icon(Icons.Default.Bedtime, contentDescription = stringResource(R.string.server_mode))
                    }
                    IconButton(onClick = { terminalViewModel.openQuickSettings() }) {
                        Icon(Icons.Default.Tune, contentDescription = stringResource(R.string.quick_settings))
                    }
                }
                if (pagerState.currentPage == PAGE_HOME) {
                    IconButton(onClick = onNavigateToQemuSettings) {
                        Icon(Icons.Default.Build, contentDescription = stringResource(R.string.home_action_qemu))
                    }
                    // Status monitor lives on the Home title bar only — it's a
                    // day-to-day diagnostic for the page that boots the VM.
                    IconButton(onClick = onNavigateToStatus) {
                        Icon(Icons.Default.MonitorHeart, contentDescription = stringResource(R.string.status_page_title))
                    }
                }
                if (pagerState.currentPage == PAGE_DISK) {
                    // Disk Image tool (convert / compress / expand) on the same
                    // title bar, next to the cleanup action: the tool is where
                    // an image gets prepared, the library is where it is picked.
                    IconButton(onClick = onNavigateToDiskImageTool) {
                        Icon(
                            Icons.Default.Build,
                            contentDescription = stringResource(R.string.disk_library_convert_title),
                        )
                    }
                    IconButton(onClick = { diskCleanupRequest++ }) {
                        Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.disk_library_cleanup))
                    }
                }
                // About lives on the Settings title bar only — reference
                // information belongs with the settings that describe the build.
                if (pagerState.currentPage == PAGE_SETTINGS) {
                    IconButton(onClick = onNavigateToAbout) {
                        Icon(Icons.Default.Info, contentDescription = stringResource(R.string.settings_about))
                    }
                }
                // Universal port-forwarding entry: an Ethernet-port glyph on
                // every pager page, matching what the page actually manages.
                IconButton(onClick = onNavigateToPortForward) {
                    Icon(
                        painter = painterResource(R.drawable.ic_ethernet_port),
                        contentDescription = stringResource(R.string.port_forward_page_title),
                    )
                }
                IconButton(onClick = { showLogViewer = true }) {
                    Icon(painterResource(R.drawable.ic_log_history), contentDescription = stringResource(R.string.log_viewer_title))
                }
                // X11 display lives on the TERMINAL title bar only (it's the
                // "leave the terminal for a desktop" jump), pinned rightmost —
                // after the global actions — so it stays the most reachable slot
                // on the one page it belongs to. Not shown on Home/Settings/Disk.
                if (pagerState.currentPage == PAGE_TERMINAL) {
                    IconButton(
                        onClick = if (pocketntSelected) {
                            { PocketNTHost.launch(context) }
                        } else {
                            onNavigateToX11
                        },
                    ) {
                        Icon(
                            Icons.Default.DesktopWindows,
                            contentDescription = stringResource(
                                if (pocketntSelected) R.string.pocketnt_open
                                else R.string.x11_open
                            ),
                        )
                    }
                }
            },
        )

        // Content area — pager grows to fill everything above the nav bar.
        // No global bottom padding here: the terminal page applies its own
        // navigationBars insets, so a pager-wide padding would double it.
        // The Home page handles its own bottom spacing.
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
                .padding(bottom = imeLift),
            // Swipe is off on the terminal page only. Its TerminalView does its
            // own vertical scrolling but does not claim the vertical axis early
            // enough, so a plain up/down drag reached the pager and turned into a
            // horizontal page change — scrolling the scrollback flipped pages.
            // The bottom navigation bar still switches pages from here.
            userScrollEnabled = pagerState.currentPage != PAGE_TERMINAL,
        ) { page ->
            when (page) {
                0 -> HomeScreen(
                    viewModel = homeViewModel,
                    windowSizeClass = windowSizeClass,
                    onNavigateToTerminal = {
                        scope.launch { pagerState.animateScrollToPage(PAGE_TERMINAL) }
                    },
                    onNavigateToX11 = onNavigateToX11,
                    onNavigateToStatus = onNavigateToStatus,
                    // The old "Backup" quick action now jumps to the disk tab,
                    // where images are exported/backed up.
                    onNavigateToDisk = {
                        scope.launch { pagerState.animateScrollToPage(PAGE_DISK) }
                    },
                    onNavigateToPortForward = onNavigateToPortForward,
                    onNavigateToPackageManager = onNavigateToPackageManager,
                    onNavigateToQemuSettings = onNavigateToQemuSettings,
                    onNavigateToPocketNT = onNavigateToPocketNT,
                    embedded = true,
                    // The Windows disk-image picker lives on this page now, so it
                    // needs the same all-files state the terminal page had.
                    hasStorageAccess = hasStorageAccess,
                    onRequestStorageAccess = ::requestStorageAccess,
                )
                PAGE_TERMINAL -> DualTerminalScreen(
                    windowSizeClass = windowSizeClass,
                    terminalViewModel = terminalViewModel,
                    onNavigateToX11 = onNavigateToX11,
                    hasStorageAccess = hasStorageAccess,
                    onRequestStorageAccess = ::requestStorageAccess,
                    pocketntSelected = pocketntSelected,
                    onNavigateToPocketNT = onNavigateToPocketNT,
                )
                PAGE_DISK -> DiskLibraryScreen(
                    windowSizeClass = windowSizeClass,
                    embedded = true,
                    hasStorageAccess = hasStorageAccess,
                    onRequestStorageAccess = ::requestStorageAccess,
                    cleanupRequest = diskCleanupRequest,
                    onCleanupConsumed = { diskCleanupRequest = 0 },
                    onOpenDiskImageTool = onNavigateToDiskImageTool,
                )
                // Settings is a top-level tab now; About moved down to
                // Settings → About, which is where reference information
                // belongs. The scripts page was removed outright rather than
                // left as a dead tab.
                PAGE_SETTINGS -> SettingsScreen(
                    windowSizeClass = windowSizeClass,
                    onNavigateBack = {},
                    // The locale is applied in attachBaseContext, so a
                    // configuration change is the only thing that re-reads it.
                    // The standalone route wires this to activity.recreate();
                    // the tab has to do it itself or picking a language there
                    // changes the setting and nothing on screen.
                    onLanguageChanged = { activity?.recreate() },
                    onNavigateToPortForward = onNavigateToPortForward,
                    onNavigateToPackageManager = onNavigateToPackageManager,
                    onNavigateToQemuSettings = onNavigateToQemuSettings,
                    onNavigateToDiskImageTool = onNavigateToDiskImageTool,
                    onNavigateToAbout = onNavigateToAbout,
                    embedded = true,
                )
            }
        }

        if (showLogViewer) {
            Dialog(
                onDismissRequest = { showLogViewer = false },
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                ),
            ) {
                val dialogView = LocalView.current
                val darkTheme = LocalPodroidDarkTheme.current
                DisposableEffect(dialogView, darkTheme) {
                    val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
                    if (dialogWindow != null) {
                        val controller = WindowCompat.getInsetsController(
                            dialogWindow, dialogWindow.decorView
                        )
                        controller.isAppearanceLightStatusBars = !darkTheme
                        controller.isAppearanceLightNavigationBars = !darkTheme
                    }
                    onDispose { }
                }
                LogViewerScreen(onClose = { showLogViewer = false })
            }
        }
        }

        // Floating bottom navigation: overlay above the pager instead of a
        // flow child under it, so swiping pages slides the page background
        // underneath the dock with no divider/seam. Pages keep their own
        // bottom content inset (rememberFloatingNavBottomInset) so their last
        // items stay reachable above the dock.
        CompactNavigationBar(
            currentPage = pagerState.currentPage,
            terminalDark = terminalDarkChrome,
            modifier = Modifier.align(Alignment.BottomCenter),
            // Instant, not animated: an animated scroll away from the terminal
            // page can be cut short by the IME-driven relayout — the terminal
            // grabs focus, the keyboard inset changes the pager's lift
            // mid-flight, and the pager settles on the page the animation
            // happened to be passing through instead of the tapped tab.
            onPageSelected = { scope.launch { pagerState.scrollToPage(it) } },
        )
    }
}

private val pageTitleRes = intArrayOf(
    R.string.pager_tab_home,
    R.string.pager_tab_terminal,
    R.string.disk_library,
    R.string.pager_tab_settings,
)

/** Pager indices. Named so no call site carries a bare index into this list. */
private const val PAGE_HOME = 0
private const val PAGE_TERMINAL = 1
private const val PAGE_DISK = 2
private const val PAGE_SETTINGS = 3

@Composable
private fun CompactNavigationBar(
    currentPage: Int,
    onPageSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    terminalDark: Boolean = false,
) {
    // Must stay index-aligned with pageTitleRes and the pager's page branches.
    val tabs = listOf(
        Pair(R.string.pager_tab_home, Icons.Default.Home),
        Pair(R.string.pager_tab_terminal, Icons.Default.Code),
        Pair(R.string.disk_library, Icons.Default.Storage),
        Pair(R.string.pager_tab_settings, Icons.Default.Settings),
    )
    val dark = LocalPodroidDarkTheme.current || terminalDark
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = PodroidTokens.Spacing.LG, vertical = 10.dp),
    ) {
        // Frosted-glass floating dock: translucent gradient fill, hairline
        // specular rim and a soft floating shadow. (A true live backdrop blur
        // is not usable here: parts of the pager are SurfaceView/terminal
        // suites, and snapshotting them every frame would cost more than the
        // dock itself — this layered glass gives the same translucent look
        // cheaply in both light and dark themes.)
        val dockShape = RoundedCornerShape(30.dp)
        val dockFill = when {
            terminalDark -> Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.16f),
                    Color.White.copy(alpha = 0.06f),
                )
            )
            dark -> Brush.verticalGradient(
                listOf(
                    Color(0xFF202329).copy(alpha = 0.72f),
                    Color(0xFF111317).copy(alpha = 0.48f),
                )
            )
            else -> Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.62f),
                    Color.White.copy(alpha = 0.30f),
                )
            )
        }
        val dockRim = Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = if (dark || terminalDark) 0.36f else 0.95f),
                Color.White.copy(alpha = if (dark || terminalDark) 0.08f else 0.45f),
                MaterialTheme.colorScheme.outline.copy(alpha = if (dark || terminalDark) 0.18f else 0.42f),
            )
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = 14.dp,
                    shape = dockShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (dark || terminalDark) 0.45f else 0.18f),
                    spotColor = Color.Black.copy(alpha = if (dark || terminalDark) 0.50f else 0.22f),
                )
                .clip(dockShape)
                .background(dockFill)
                .border(BorderStroke(1.dp, dockRim), dockShape),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .padding(horizontal = 6.dp),
            ) {
                val tabWidth = maxWidth / tabs.size
                val tabWidthPx = with(LocalDensity.current) { tabWidth.toPx() }
                // One highlight pill slides between tab slots; the value is read
                // only inside the offset lambda so the 260 ms transition is
                // placement work, not 60 fps recomposition.
                val indicatorX = remember { Animatable(0f) }
                LaunchedEffect(currentPage, tabWidthPx) {
                    indicatorX.animateTo(
                        targetValue = tabWidthPx * currentPage,
                        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
                    )
                }
                Box(
                    modifier = Modifier
                        .offset { IntOffset(indicatorX.value.roundToInt(), 0) }
                        .width(tabWidth)
                        .fillMaxHeight()
                        .padding(vertical = 6.dp)
                        .clip(CircleShape)
                        .background(
                            MaterialTheme.colorScheme.primary.copy(alpha = if (terminalDark) 0.18f else 0.22f)
                        )
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                            CircleShape,
                        ),
                )
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEachIndexed { index, (labelRes, icon) ->
                        val selected = currentPage == index
                        val interaction = remember { MutableInteractionSource() }
                        val contentColor by animateColorAsState(
                            targetValue = when {
                                selected && dark -> MaterialTheme.colorScheme.primary
                                selected -> MaterialTheme.colorScheme.onSurface
                                terminalDark -> Color(0xFFB6C7BF)
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            label = "dockContent",
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(58.dp)
                                .padding(vertical = 6.dp)
                                .podroidPressScale(interaction, 0.92f)
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = LocalIndication.current,
                                    onClick = { onPageSelected(index) },
                                )
                                .fillMaxHeight(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = stringResource(labelRes),
                                modifier = Modifier.size(19.dp),
                                tint = contentColor,
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = stringResource(labelRes),
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = contentColor,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
