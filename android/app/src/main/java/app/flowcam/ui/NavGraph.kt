package app.flowcam.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.flowcam.MainActivity
import app.flowcam.core.ConnectMode
import app.flowcam.core.LinkState
import app.flowcam.core.Pairing
import app.flowcam.stream.StreamService
import app.flowcam.stream.StreamState
import app.flowcam.ui.components.NavTab
import app.flowcam.ui.theme.FlowCamTheme

private object Routes {
    const val ONBOARDING = "onboarding"
    const val MAIN = "main"
    const val CONNECTING = "connecting"
    const val LIVE = "live"
    const val RECONNECTING = "reconnecting"
    const val PAIRING = "pairing"
    const val MANUAL_CONNECT = "manualConnect"
    const val SETTINGS = "settings"
    const val STEALTH = "stealth"
}

@Composable
fun FlowCamNavHost(activity: MainActivity) {
    val settings = activity.settings
    val nav = rememberNavController()
    val ui by StreamState.ui.collectAsStateWithLifecycle()
    var hasBeenLive by remember { mutableStateOf(false) }

    // Drives the automatic screen transitions the mockups imply (Connecting -> Live,
    // Live -> Reconnecting on link loss, any streaming screen -> Main once stopped).
    LaunchedEffect(ui.link, ui.running) {
        val current = nav.currentDestination?.route
        if (!ui.running) {
            hasBeenLive = false
            if (current == Routes.CONNECTING || current == Routes.LIVE || current == Routes.RECONNECTING) {
                nav.popBackStack(Routes.MAIN, inclusive = false)
            }
            return@LaunchedEffect
        }
        val connected = ui.link == LinkState.CONNECTED_USB || ui.link == LinkState.CONNECTED_WIFI
        if (connected) {
            hasBeenLive = true
            if (current != Routes.LIVE) nav.navigate(Routes.LIVE) { popUpTo(Routes.MAIN) { inclusive = false } }
        } else if (hasBeenLive && current == Routes.LIVE) {
            nav.navigate(Routes.RECONNECTING)
        }
    }

    FlowCamTheme {
        NavHost(nav, startDestination = if (settings.onboarded) Routes.MAIN else Routes.ONBOARDING) {
            composable(Routes.ONBOARDING) {
                OnboardingScreen(activity) {
                    nav.navigate(Routes.MAIN) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                }
            }
            composable(Routes.MAIN) {
                MainScreen(
                    settings = settings,
                    onStart = { StreamService.start(activity); nav.navigate(Routes.CONNECTING) },
                    onChangePairing = { nav.navigate(Routes.PAIRING) },
                    onNavigateTab = { tab -> navigateTab(nav, tab) },
                )
            }
            composable(Routes.CONNECTING) {
                ConnectingScreen(
                    ui = ui,
                    mode = settings.mode,
                    paired = settings.pairing,
                    onCancel = { StreamService.stop(activity); nav.popBackStack(Routes.MAIN, inclusive = false) },
                    onEnterManually = { nav.navigate(Routes.MANUAL_CONNECT) },
                )
            }
            composable(Routes.LIVE) {
                var showPreview by remember { mutableStateOf(settings.showPreview) }
                LiveScreen(
                    ui = ui,
                    linkLabel = linkLabel(ui.link, settings.mode, settings.pairing),
                    showPreview = showPreview,
                    onTogglePreview = { showPreview = it; settings.showPreview = it },
                    autoDimOnHeat = settings.autoDimOnHeat,
                    onStealth = { activity.setStealth(true); nav.navigate(Routes.STEALTH) },
                    onStop = { StreamService.stop(activity); nav.popBackStack(Routes.MAIN, inclusive = false) },
                )
            }
            composable(Routes.RECONNECTING) {
                ReconnectingScreen(
                    ui = ui,
                    paired = settings.pairing,
                    onRetry = { nav.navigate(Routes.CONNECTING) { popUpTo(Routes.LIVE) { inclusive = true } } },
                    onStop = { StreamService.stop(activity); nav.popBackStack(Routes.MAIN, inclusive = false) },
                )
            }
            composable(Routes.PAIRING) {
                PairingScreen(
                    activity = activity,
                    settings = settings,
                    onEnterManually = { nav.navigate(Routes.MANUAL_CONNECT) },
                    onNavigateTab = { tab -> navigateTab(nav, tab) },
                )
            }
            composable(Routes.MANUAL_CONNECT) {
                ManualConnectScreen(
                    onBack = { nav.popBackStack() },
                    onSave = { p -> settings.pairing = p; nav.popBackStack() },
                )
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(activity = activity, settings = settings, ui = ui, onNavigateTab = { tab -> navigateTab(nav, tab) })
            }
            composable(Routes.STEALTH) {
                StealthScreen(
                    linkLabel = linkLabel(ui.link, settings.mode, settings.pairing),
                    onWake = { activity.setStealth(false); nav.popBackStack() },
                )
            }
        }
    }
}

private fun navigateTab(nav: NavHostController, tab: NavTab) {
    if (nav.currentDestination?.route == tab.route) return
    if (tab.route == Routes.MAIN) {
        // Returning to the start destination: it's always resident at the bottom of the
        // back stack (never popped), so a plain pop suffices. Using navigate() with
        // popUpTo(MAIN) here is the degenerate case where the popUpTo anchor and the
        // navigate target are the same route, which Navigation Compose does not handle
        // as a normal "switch tabs" transition — it was silently no-op'ing instead of
        // bringing Main back to the front.
        nav.popBackStack(Routes.MAIN, inclusive = false)
        return
    }
    nav.navigate(tab.route) {
        popUpTo(Routes.MAIN) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

private fun linkLabel(link: LinkState, mode: ConnectMode, paired: Pairing?): String {
    val transport = when (link) {
        LinkState.CONNECTED_USB -> "USB"
        LinkState.CONNECTED_WIFI -> "Wi-Fi"
        else -> mode.name
    }
    val host = paired?.host
    return if (host != null) "$transport · $host" else transport
}
