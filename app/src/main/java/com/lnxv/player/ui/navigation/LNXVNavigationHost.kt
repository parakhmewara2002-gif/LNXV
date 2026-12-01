package com.lnxv.player.ui.navigation

import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.lnxv.player.ui.home.HomeScreen
import com.lnxv.player.ui.home.HomeViewModel
import com.lnxv.player.ui.player.PlayerScreen
import com.lnxv.player.ui.player.PlayerViewModel
import com.lnxv.player.ui.settings.SettingsScreen
import com.lnxv.player.ui.settings.SettingsViewModel
import com.lnxv.player.ui.vault.VaultScreen
import com.lnxv.player.ui.vault.VaultViewModel

private const val IOS_NAV_MS = 300
private val IosNavEasing = FastOutSlowInEasing
private fun isPlayerEntry(entry: NavBackStackEntry?): Boolean = entry?.destination?.route == Screen.Player.route

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun LNXVNavigationHost(navController: NavHostController) {
    // On vault lock, remove vault screens / vault playback from the back stack.
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as com.lnxv.player.LNXVApplication
    androidx.compose.runtime.LaunchedEffect(navController) {
        app.lockEvents.collect {
            val route = navController.currentDestination?.route
            if (route == Screen.Vault.route || route == Screen.Player.route) {
                navController.popBackStack(Screen.Home.route, inclusive = false)
            }
        }
    }
    // "Open with": navigate to the player when MainActivity accepted a VIEW intent.
    androidx.compose.runtime.LaunchedEffect(navController) {
        app.pendingOpenVideoId.collect { id ->
            if (id != null) {
                navController.navigate(Screen.Player.createRoute(id)) { launchSingleTop = true }
                app.pendingOpenVideoId.value = null
            }
        }
    }
    // Only the system "animations off" switch snaps transitions. "Reduce effects" (blur/glass) must not: on phones
    // the app classes as low-end it used to turn every push/pop into an instant switch.
    val reduce = com.lnxv.player.core.design.LocalReduceMotion.current
    // Short fixed-length tweens with a smooth decelerating curve. Springs have a long tail that keeps the (blur/glass
    // heavy) screens animating for ~600 ms, and fading a whole screen forces an offscreen layer every frame, which
    // is what made push/pop stutter. Slides are plain translations (cheap); only player routes fade.
    val smooth = androidx.compose.animation.core.CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val slideSpec = if (reduce) androidx.compose.animation.core.snap<androidx.compose.ui.unit.IntOffset>()
        else androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntOffset>(320, easing = smooth)
    SharedTransitionLayout {
    androidx.compose.runtime.CompositionLocalProvider(
        com.lnxv.player.core.design.LocalSharedTransitionScope provides this
    ) {
    NavHost(
        navController = navController,
        // Solid theme colour behind every destination: during push/pop the faded/dimmed screen must reveal the
        // theme background, never the window's black.
        modifier = Modifier.background(com.lnxv.player.core.design.LocalLNXVColors.current.background),
        startDestination = Screen.Home.route,
        // iOS-style push/pop: new screen slides in from the right while the old one shifts ~30% left and dims;
        // back reverses. Routes to/from the player fade and scale instead.
        enterTransition = {
            when {
                reduce -> androidx.compose.animation.EnterTransition.None
                isPlayerEntry(targetState) ->
                    fadeIn(tween(180)) + scaleIn(tween(240, easing = smooth), initialScale = 0.96f)
                else -> slideInHorizontally(slideSpec) { it }
            }
        },
        exitTransition = {
            when {
                reduce -> androidx.compose.animation.ExitTransition.None
                isPlayerEntry(targetState) -> fadeOut(tween(140))
                else -> slideOutHorizontally(slideSpec) { -(it * 0.30f).toInt() }
            }
        },
        popEnterTransition = {
            when {
                reduce -> androidx.compose.animation.EnterTransition.None
                isPlayerEntry(initialState) -> fadeIn(tween(160))
                else -> slideInHorizontally(slideSpec) { -(it * 0.30f).toInt() }
            }
        },
        popExitTransition = {
            when {
                reduce -> androidx.compose.animation.ExitTransition.None
                isPlayerEntry(initialState) ->
                    fadeOut(tween(140)) + scaleOut(tween(200, easing = smooth), targetScale = 0.96f)
                else -> slideOutHorizontally(slideSpec) { it }
            }
        }
    ) {
        composable(Screen.Home.route) {
          androidx.compose.runtime.CompositionLocalProvider(
            com.lnxv.player.core.design.LocalNavAnimatedScope provides this
          ) {
            val homeViewModel: HomeViewModel = org.koin.androidx.compose.koinViewModel()
            HomeScreen(
                viewModel = homeViewModel,
                onVideoClick = { video ->
                    navController.navigate(Screen.Player.createRoute(video.id))
                },
                onFolderClick = { folder ->
                    homeViewModel.openFolder(folder.path)
                },
                onVaultClick = {
                    navController.navigate(Screen.Vault.route)
                },
                onSettingsClick = {
                    navController.navigate(Screen.Settings.route)
                },
                onReceiveClick = {
                    navController.navigate(Screen.Receive.route)
                },
                onYouTubeClick = {
                    navController.navigate(Screen.YouTube.route)
                }
            )
          }
        }

        composable(
            route = Screen.Player.route,
            arguments = listOf(navArgument("videoId") { type = NavType.LongType })
        ) { backStackEntry ->
          androidx.compose.runtime.CompositionLocalProvider(
            com.lnxv.player.core.design.LocalNavAnimatedScope provides this
          ) {
            val videoId = backStackEntry.arguments?.getLong("videoId") ?: 0L
            val playerViewModel: PlayerViewModel = org.koin.androidx.compose.koinViewModel()
            val playerUi by playerViewModel.uiState.collectAsState()
            val ctx = androidx.compose.ui.platform.LocalContext.current
            androidx.compose.runtime.LaunchedEffect(Unit) {
                app.playerManager.playbackError.collect { msg ->
                    if (msg != null) {
                        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                        app.playerManager.clearPlaybackError()
                    }
                }
            }
            androidx.compose.runtime.LaunchedEffect(playerUi.accessDenied) {
                if (playerUi.accessDenied) navController.popBackStack()
            }
            // FLAG_SECURE while a vault item is open in the player (reference-counted together with the vault list)
            val isVaultItem = playerUi.currentVideo?.isVault == true
            com.lnxv.player.core.design.SecureScreen(enabled = isVaultItem)
            com.lnxv.player.core.design.LNXVPlayerTheme {
                PlayerScreen(
                    videoId = videoId,
                    viewModel = playerViewModel,
                    onBackClick = { navController.popBackStack() }
                )
            }
          }
        }

        composable(Screen.Vault.route) {
            val vaultViewModel: VaultViewModel = org.koin.androidx.compose.koinViewModel()
            VaultScreen(
                viewModel = vaultViewModel,
                onBackClick = { navController.popBackStack() },
                onVideoClick = { video ->
                    navController.navigate(Screen.Player.createRoute(video.id))
                }
            )
        }

        composable(Screen.Settings.route) {
            val settingsViewModel: SettingsViewModel = org.koin.androidx.compose.koinViewModel()
            SettingsScreen(
                viewModel = settingsViewModel,
                onBackClick = { navController.popBackStack() },
                onOpenLicenses = { navController.navigate(Screen.Licenses.route) }
            )
        }

        composable(Screen.Receive.route) {
            com.lnxv.player.multiscreen.MultiScreenReceiverScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.Licenses.route) {
            com.lnxv.player.ui.settings.LicensesScreen(onBackClick = { navController.popBackStack() })
        }

        composable(Screen.YouTube.route) {
            com.lnxv.player.ui.youtube.YouTubeScreen(
                session = app.session,
                onBack = { navController.popBackStack() }
            )
        }
    }
    }
    }
}
