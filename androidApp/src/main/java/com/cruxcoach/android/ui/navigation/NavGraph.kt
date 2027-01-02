package com.cruxcoach.android.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Groups
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.cruxcoach.android.ui.onboarding.*
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeveloperBoard
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.*
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.cruxcoach.android.ui.climb.ClimbLogScreen
import com.cruxcoach.android.ui.dashboard.DashboardScreen
import com.cruxcoach.android.ui.plan.SessionDetailScreen
import com.cruxcoach.android.ui.plan.WeekOverviewScreen
import com.cruxcoach.android.ui.exercises.ExerciseLibraryScreen
import com.cruxcoach.android.ui.training.trainingGraph
import com.cruxcoach.android.spraywall.SprayWallFeature
import com.cruxcoach.android.ui.spraywall.SprayWallMenuViewModel
import com.cruxcoach.android.ui.spraywall.SprayWallRoutes
import com.cruxcoach.android.ui.spraywall.sprayWallGraph
import com.cruxcoach.android.ui.onboarding.OnboardingScreen
import com.cruxcoach.android.ui.navigation.StartViewModel
import com.cruxcoach.android.ui.whatsnew.WhatsNewHost
import com.cruxcoach.android.ui.settings.AppShareScreen
import com.cruxcoach.android.ui.settings.LicensesScreen
import com.cruxcoach.android.ui.settings.SettingsPage
import com.cruxcoach.android.ui.settings.AssessmentScreen
import com.cruxcoach.android.ui.settings.ProfileAssessmentScreen
import com.cruxcoach.android.ui.settings.SettingsScreen
import com.cruxcoach.android.ui.stats.StatsScreen
import com.cruxcoach.android.ui.bodystat.BodyStatScreen
import com.cruxcoach.android.ui.bodystat.DataExportScreen
import com.cruxcoach.android.ui.bodystat.DataImportScreen
import androidx.compose.runtime.rememberCoroutineScope
import androidx.navigation.NavType
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.cruxcoach.android.ui.board.BoardBrowserScreen
import com.cruxcoach.android.ui.board.BoardBrowserViewModel
import com.cruxcoach.android.ui.board.BoardFilterScreen
import com.cruxcoach.android.ui.board.BoardClimbDetailScreen
import com.cruxcoach.android.ui.board.BoardClimbHistoryScreen
import com.cruxcoach.android.ui.board.BoardListDetailScreen
import com.cruxcoach.android.ui.board.BoardListsScreen
import com.cruxcoach.android.ui.board.BoardLogbookScreen
import com.cruxcoach.android.ui.map.MapScreen
import com.cruxcoach.android.ui.board.sync.BoardSyncScreen
import com.cruxcoach.android.ui.common.LocalBleShareManager
import com.cruxcoach.android.ui.common.LocalBoardSessionManager
import com.cruxcoach.android.ui.common.LocalBoardSyncManager
import com.cruxcoach.android.ui.common.LocalNavigateToSync
import com.cruxcoach.android.ui.common.LocalOpenClimbDetail
import com.cruxcoach.android.ui.common.LocalOpenPlaylistPlayer
import com.cruxcoach.android.ui.common.LocalPlaylistPlayback
import com.cruxcoach.android.ui.common.LocalSessionGattBridge
import com.cruxcoach.android.ui.common.LocalSessionQueueManager
import com.cruxcoach.android.ble.BlePermissionHelper
import com.cruxcoach.android.data.CruxRelayManager
import com.cruxcoach.android.data.RelayError
import com.cruxcoach.android.ui.workout.ActiveWorkoutScreen
import com.cruxcoach.android.ui.workout.PostWorkoutScreen
import com.cruxcoach.android.ui.devcontact.DevChatScreen
import com.cruxcoach.android.ui.devcontact.BugReportScreen
import com.cruxcoach.android.ui.devcontact.BugReportListScreen
import com.cruxcoach.android.ui.devcontact.FeatureRequestScreen
import com.cruxcoach.android.ui.devcontact.FeatureRequestListScreen
import com.cruxcoach.android.ui.devcontact.CrashReportListScreen
import com.cruxcoach.android.ui.devcontact.AnnouncementsScreen
import com.cruxcoach.android.ui.devcontact.MessageThreadScreen
import com.cruxcoach.android.ui.settings.KeyManagementScreen
import com.cruxcoach.android.ui.settings.KeyImportScreen
import com.cruxcoach.android.nostr.NostrConfig
import com.cruxcoach.android.payment.ui.PaymentViewModel
import com.cruxcoach.android.ui.common.AlertDialog
import com.cruxcoach.android.util.PerfLogger
import com.cruxcoach.android.ui.training.openTrainingArea

object Routes {
    const val ONBOARDING = "onboarding"
    const val DASHBOARD = "dashboard"
    const val WEEK_PLAN = "week_plan"
    const val SESSION_DETAIL = "session_detail/{sessionId}"
    const val ACTIVE_WORKOUT = "active_workout/{sessionId}"
    const val POST_WORKOUT = "post_workout/{sessionId}/{durationMin}/{completedCount}"
    const val CLIMB_LOG = "climb_log"
    const val STATS = "stats"
    const val EXERCISE_LIBRARY = "exercise_library"
    const val BOARD_BROWSER = "board_browser"
    const val BOARD_FILTER = "board_filter"
    const val BOARD_CLIMB_DETAIL = "board_climb_detail/{climbUuid}/{angle}?author={author}"
    const val PAINTBOX = "paintbox"
    const val CLIMB_CREATOR = "climb_creator?forkUuid={forkUuid}&editUuid={editUuid}"
    fun climbCreator(forkUuid: String? = null, editUuid: String? = null): String {
        val qs = buildList {
            forkUuid?.let { add("forkUuid=$it") }
            editUuid?.let { add("editUuid=$it") }
        }
        return if (qs.isEmpty()) "climb_creator" else "climb_creator?${qs.joinToString("&")}"
    }
    const val BOARD_LOGBOOK = "board_logbook"
    /** The year in review (#64) of one year. */
    const val YEAR_REVIEW = "year_review/{year}"
    fun yearReview(year: Int) = "year_review/$year"
    const val BOARD_SYNC = "board_sync"
    const val BOARD_LISTS = "board_lists"
    const val BOARD_LOGBOOK_HISTORY = "board_logbook_history"
    const val BOARD_LIST_DETAIL = "board_list_detail/{listId}"
    const val PLAYLIST_DETAIL = "playlist_detail/{listId}"
    const val PLAYLIST_GENERATOR = "playlist_generator"
    /** The generator with an optional preset (FEAT-071: the coach's board session); the bare route still works. */
    const val PLAYLIST_GENERATOR_PATTERN = "playlist_generator?type={type}&minutes={minutes}"
    fun playlistGenerator(type: String? = null, minutes: Int? = null): String {
        val q = listOfNotNull(type?.let { "type=$it" }, minutes?.let { "minutes=$it" })
        return if (q.isEmpty()) PLAYLIST_GENERATOR else PLAYLIST_GENERATOR + "?" + q.joinToString("&")
    }
    const val PLAYLIST_IMPORT = "playlist_import/{payload}"
    const val PLAYLIST_PLAYER = "playlist_player"
    const val BOARD_MAP = "board_map"
    const val BOARD_GAMES = "board_games?climbUuid={climbUuid}&angle={angle}"
    const val BODY_STAT = "body_stat"
    const val DATA_IMPORT = "data_import"
    const val DATA_EXPORT = "data_export"
    const val AURORA_MIGRATION = "aurora_migration"
    const val MOONBOARD_CSV_IMPORT = "moonboard_csv_import"
    const val SETTINGS = "settings"
    const val PROFILE_ASSESSMENT = "profile_assessment"
    const val APP_SHARE = "app_share"
    const val LICENSES = "licenses"
    const val HOLD_TYPE_REVIEW = "hold_type_review"
    const val HOLD_TYPE_CHECK = "hold_type_check"
    const val ASSESSMENT = "assessment"
    const val DEV_CHAT = "dev_chat"
    const val BUG_REPORT = "bug_report?title={title}&description={description}&kilterDiagnostics={kilterDiagnostics}"
    const val BUG_REPORT_LIST = "bug_report_list"
    const val FEATURE_REQUEST = "feature_request"
    const val FEATURE_REQUEST_LIST = "feature_request_list"
    const val CRASH_REPORT_LIST = "crash_report_list"
    const val ANNOUNCEMENTS = "announcements"
    const val KEY_MANAGEMENT = "key_management"
    const val KEY_IMPORT = "key_import"
    const val BACKUP_SETTINGS = "backup_settings"
    /** Settings opened on "Bugs & feature requests" (reply notifications). */
    const val SUPPORT_SETTINGS = "support_settings"
    /** Settings opened on the board catalogues (wall games without hold positions, PaintBox without a board). */
    const val CATALOGUE_SETTINGS = "catalogue_settings"
    const val NOSTR_PROFILE = "nostr_profile"
    const val SETTER_DETAIL = "setter_detail/{setterPubkey}"
    fun setterDetail(pubkey: String) = "setter_detail/$pubkey"
    const val SETTERS_LIST = "setters_list"
    const val MY_KILTER_CLIMBS = "my_kilter_climbs"
    const val MESSAGE_THREAD = "message_thread/{eventId}"
    /**
     * The in-app community client (#61). An invite link opened from outside waits in memory
     * (`CommunityInviteInbox`), never in the route, which Android keeps in saved state.
     */
    const val COMMUNITY = "community"
    /** `focus`: a message to show first, opened from a buzz:// link. */
    const val COMMUNITY_ROOM = "community_room/{channelId}/{type}?focus={focus}"
    const val COMMUNITY_THREAD = "community_thread/{channelId}/{type}/{rootId}"
    /** The community search; `room`: limited to that room (removable on the screen). */
    const val COMMUNITY_SEARCH = "community_search?room={room}"
    fun community() = COMMUNITY
    fun communitySearch(room: String? = null) = "community_search" + (room?.let { "?room=$it" } ?: "")

    /** A deep link that opens Community (an invite link from outside, see `communityInviteRoute`). */
    fun isCommunity(route: String) = route == COMMUNITY

    /** A community notification's room or thread (`communityNotificationRoute`). */
    fun isCommunityTarget(route: String) = com.cruxcoach.android.communityclient.communityNotificationRoute(route) != null
    fun communityRoom(channelId: String, type: String, focus: String? = null) =
        "community_room/$channelId/$type" + (focus?.let { "?focus=$it" } ?: "")
    fun communityThread(channelId: String, type: String, rootId: String) = "community_thread/$channelId/$type/$rootId"
    fun sessionDetail(sessionId: Long) = "session_detail/$sessionId"
    fun activeWorkout(sessionId: Long) = "active_workout/$sessionId"
    fun postWorkout(sessionId: Long, durationMin: Int, completedCount: Int) =
        "post_workout/$sessionId/$durationMin/$completedCount"
    fun boardClimbDetail(climbUuid: String, angle: Int) = "board_climb_detail/$climbUuid/$angle"
    fun boardListDetail(listId: Long) = "board_list_detail/$listId"
    /** Wall games; with a climb, endurance and traverse start from it. */
    fun boardGames(climbUuid: String? = null, angle: Int? = null): String =
        if (climbUuid == null) "board_games"
        else "board_games?climbUuid=${android.net.Uri.encode(climbUuid)}&angle=${angle ?: -1}"
    fun playlistDetail(listId: Long) = "playlist_detail/$listId"
    fun messageThread(eventId: String) = "message_thread/$eventId"
    fun bugReport(title: String = "", description: String = "", attachKilterDiagnostics: Boolean = false): String {
        val t = android.net.Uri.encode(title)
        val d = android.net.Uri.encode(description)
        return "bug_report?title=$t&description=$d&kilterDiagnostics=${if (attachKilterDiagnostics) 1 else 0}"
    }
}

data class BottomNavItem(
    val route: String,
    val label: String,
    val icon: ImageVector
)

// Bottom bar hidden for first release — only Board Browser is ready.
// Restore other tabs when Training, Loggen, Stats are mature:
// val bottomNavItems = listOf(
//     BottomNavItem(Routes.BOARD_BROWSER, "Board", Icons.Default.DeveloperBoard),
//     BottomNavItem(Routes.DASHBOARD, "Training", Icons.Default.FitnessCenter),
//     BottomNavItem(Routes.CLIMB_LOG, "Loggen", Icons.Default.Create),
//     BottomNavItem(Routes.STATS, "Stats", Icons.AutoMirrored.Filled.TrendingUp)
// )
val bottomNavItems = emptyList<BottomNavItem>()

private val bottomBarRoutes = emptySet<String>()

// Routes where screen should stay on (board tab)
private val wakeLockRoutes = setOf(
    Routes.BOARD_BROWSER, Routes.BOARD_CLIMB_DETAIL, Routes.BOARD_LOGBOOK,
    Routes.BOARD_LISTS, Routes.BOARD_LIST_DETAIL, Routes.BOARD_SYNC,
    Routes.PLAYLIST_DETAIL, Routes.PLAYLIST_PLAYER, Routes.BOARD_GAMES,
)

/**
 * An account change restarts the app with the backup page on top. During the setup that page would cover the
 * setup's own search for the backup and its "backup found" question, so the restore it promised to continue
 * never went on by itself.
 */
internal fun hiddenDuringSetup(route: String, startDestination: String): Boolean =
    startDestination == Routes.ONBOARDING && route == Routes.BACKUP_SETTINGS

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CruxCoachNavHost(
    navController: NavHostController = rememberNavController(),
    deepLinkRoute: String? = null,
    onDeepLinkConsumed: () -> Unit = {}
) {
    PerfLogger.milestone("NavHost composing")
    val context = LocalContext.current
    val startViewModel: StartViewModel = hiltViewModel()
    PerfLogger.milestone("StartViewModel obtained from Hilt")

    // Fast path: cached onboarding flag avoids the DataStore read on hot startup.
    // The cache key is named "has_user_profile" for legacy reasons but now means
    // "onboarding has been completed" — there is no actual user profile row.
    val cachedOnboardingDone = remember {
        context.getSharedPreferences("app_cache", android.content.Context.MODE_PRIVATE)
            .getBoolean("has_user_profile", false)
    }

    var startDestination by remember {
        mutableStateOf(if (cachedOnboardingDone) Routes.BOARD_BROWSER else null)
    }

    if (startDestination == null) {
        LaunchedEffect(Unit) {
            val done = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                PerfLogger.trace("isAppSetUp()") {
                    startViewModel.isAppSetUp()
                }
            }
            if (done) {
                context.getSharedPreferences("app_cache", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("has_user_profile", true).apply()
            }
            startDestination = if (done) Routes.BOARD_BROWSER else Routes.ONBOARDING
            PerfLogger.milestone("startDestination=$startDestination")
        }
    } else {
        PerfLogger.milestone("startDestination=$startDestination (cached)")
    }

    val dest = startDestination ?: return

    // Scaffold subcomposes NavHost: this effect can run before its graph is set,
    // especially on cold deep-link launches. Keep the route pending until the
    // controller has an entry, then navigate and acknowledge it below.
    LaunchedEffect(navController, deepLinkRoute) {
        val route = deepLinkRoute ?: return@LaunchedEffect
        navController.currentBackStackEntryFlow.first()
        when {
            hiddenDuringSetup(route, dest) -> Unit
            // A community notification: its room or thread, a fresh screen unless it is on top.
            Routes.isCommunityTarget(route) ->
                com.cruxcoach.android.communityclient.openCommunityTarget(navController, route)
            route.startsWith("board_climb_detail/") -> navController.openLinkedClimb(route)
            route == Routes.ANNOUNCEMENTS ||
            route == Routes.DEV_CHAT ||
            route == Routes.SETTINGS ||
            route == Routes.BACKUP_SETTINGS ||
            route == Routes.SUPPORT_SETTINGS ||
            route == Routes.APP_SHARE ||
            route == Routes.MOONBOARD_CSV_IMPORT ||
            route.startsWith("message_thread/") ||
            Routes.isCommunity(route) ||
            route.startsWith("playlist_import/") ->
                navController.navigate(route) { launchSingleTop = true }
            // Training reminder: back to the training area's Today, never a second one on the stack.
            route == com.cruxcoach.android.ui.training.TrainingRoutes.TODAY ->
                navController.openTrainingArea(route)
            route == com.cruxcoach.android.ui.training.TrainingRoutes.BODY -> {
                // Body reminder: the body screen above Today, so Back leads into the training area.
                val today = com.cruxcoach.android.ui.training.TrainingRoutes.TODAY
                if (runCatching { navController.getBackStackEntry(today) }.isFailure) navController.navigate(today)
                navController.navigate(route) { launchSingleTop = true }
            }
            route.startsWith("board_sync") -> {
                // Deep link: board_sync?localDbUrl=http://...
                val localDbUrl = android.net.Uri.parse("nav://$route")
                    .getQueryParameter("localDbUrl")
                    ?.let { android.net.Uri.decode(it) }
                if (localDbUrl != null) {
                    // Stage — the actual download starts only after the user
                    // confirms in BoardSyncScreen's dialog. Never auto-import.
                    startViewModel.syncManager.stageLocalImport(localDbUrl)
                }
                val offlineShare = android.net.Uri.parse("nav://$route")
                    .getQueryParameter("offlineShare")
                    ?.let { android.net.Uri.decode(it) }
                    ?.let { android.net.Uri.parse(it) }
                    ?.let { com.cruxcoach.android.util.LocalShareProtocol.parseInvitation(it) }
                if (offlineShare != null) {
                    startViewModel.syncManager.stageOfflineShare(offlineShare)
                }
                val connectedShare = android.net.Uri.parse("nav://$route")
                    .getQueryParameter("connectedShare")
                    ?.let { android.net.Uri.decode(it) }
                    ?.let { android.net.Uri.parse(it) }
                    ?.let {
                        com.cruxcoach.android.util.LocalShareProtocol
                            .parseConnectedInvitation(it)
                    }
                if (connectedShare != null) {
                    startViewModel.syncManager.stageConnectedShare(connectedShare)
                }
                navController.navigate(Routes.BOARD_SYNC) { launchSingleTop = true }
            }
        }
        onDeepLinkConsumed()
    }

    // Wake lock and bottom bar read navBackStackEntry in their own composables,
    // so navigation changes only recompose THEM — not the entire NavHost.
    WakeLockEffect(navController, startViewModel)
    // Timing marks of the community's navigations, for measuring on a phone (silent unless switched on there).
    com.cruxcoach.android.communityclient.CommunityNavMarksEffect(navController)

    CompositionLocalProvider(
        LocalBleShareManager provides startViewModel.bleShareManager,
        LocalBoardSessionManager provides startViewModel.sessionManager,
        LocalBoardSyncManager provides startViewModel.syncManager,
        LocalSessionQueueManager provides startViewModel.queueManager,
        LocalSessionGattBridge provides startViewModel.gattBridge,
        LocalPlaylistPlayback provides startViewModel.playbackCoordinator,
        LocalNavigateToSync provides { navController.navigate(Routes.BOARD_SYNC) },
        LocalOpenPlaylistPlayer provides {
            navController.navigate(Routes.PLAYLIST_PLAYER) { launchSingleTop = true }
        },
        LocalOpenClimbDetail provides { uuid, angle ->
            navController.navigate(Routes.boardClimbDetail(uuid, angle)) { launchSingleTop = true }
        },
    ) {
    CruxRelayDisclosureEffect(startViewModel.cruxRelayManager)
    CruxRelayAdvertisingPermissionEffect(startViewModel.cruxRelayManager)
    Scaffold(
        bottomBar = { CruxCoachBottomBar(navController) }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = dest,
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            // Short into, out of and within the community; every other move keeps the default cross-fade.
            enterTransition = { CommunityTransitions.enter(initialState.destination.route, targetState.destination.route) },
            exitTransition = { CommunityTransitions.exit(initialState.destination.route, targetState.destination.route) },
            popEnterTransition = { CommunityTransitions.popEnter(initialState.destination.route, targetState.destination.route) },
            popExitTransition = { CommunityTransitions.popExit(initialState.destination.route, targetState.destination.route) },
        ) {
            composable(Routes.ONBOARDING) {
                // Onboarding is the highest-blast-radius first-launch flow:
                // a render throw before `setOnboardingCompleted(true)` lands
                // would brick the app in a cold-install crash loop. The
                // boundary surfaces a reported error UI instead.
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "Onboarding",
                    onNavigateBack = { navController.goBack() },
                ) {
                    OnboardingScreen(
                        onComplete = {
                            navController.navigate(Routes.BOARD_BROWSER) {
                                popUpTo(Routes.ONBOARDING) { inclusive = true }
                            }
                        },
                        onNavigateToKeyImport = { navController.navigate(Routes.KEY_IMPORT) },
                        // KeyManagementScreen as a forward push (not a popUpTo).
                        // Onboarding's NavBackStackEntry stays on the stack, so
                        // hitting back from KeyManagementScreen returns the user
                        // to the same onboarding step they were on (state +
                        // ViewModel preserved via the survived BackStackEntry).
                        onNavigateToKeyManagement = { navController.navigate(Routes.KEY_MANAGEMENT) },
                        onNavigateToMoonBoardImport = {
                            navController.navigate(Routes.MOONBOARD_CSV_IMPORT)
                        },
                        onNavigateToDataImport = {
                            navController.navigate(Routes.DATA_IMPORT)
                        },
                    )
                }
            }

            composable(Routes.DASHBOARD) {
                DashboardScreen(
                    onNavigateToWeekPlan = {
                        navController.navigate(Routes.WEEK_PLAN) {
                            launchSingleTop = true
                        }
                    },
                    onNavigateToStats = {
                        navController.navigate(Routes.STATS) {
                            popUpTo(Routes.BOARD_BROWSER) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onNavigateToClimbLog = {
                        navController.navigate(Routes.CLIMB_LOG) {
                            popUpTo(Routes.BOARD_BROWSER) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onNavigateToExerciseLibrary = { navController.navigate(Routes.EXERCISE_LIBRARY) },
                    onNavigateToSettings = { navController.navigate(Routes.SETTINGS) }
                )
            }

            composable(Routes.WEEK_PLAN) {
                WeekOverviewScreen(
                    onNavigateToSession = { sessionId ->
                        navController.navigate(Routes.sessionDetail(sessionId))
                    },
                    onNavigateBack = { navController.goBack() }
                )
            }

            composable(Routes.SESSION_DETAIL) { backStackEntry ->
                val sessionId = backStackEntry.arguments?.getString("sessionId")?.toLongOrNull() ?: 0
                SessionDetailScreen(
                    sessionId = sessionId,
                    onStartWorkout = {
                        navController.navigate(Routes.activeWorkout(sessionId))
                    },
                    onNavigateBack = { navController.goBack() },
                    onNavigateToBugReport = { title, desc ->
                        navController.navigate(Routes.bugReport(title, desc))
                    }
                )
            }

            composable(Routes.ACTIVE_WORKOUT) { backStackEntry ->
                val sessionId = backStackEntry.arguments?.getString("sessionId")?.toLongOrNull() ?: 0
                ActiveWorkoutScreen(
                    sessionId = sessionId,
                    onFinish = { finishSessionId, durationMin, completedCount ->
                        navController.navigate(Routes.postWorkout(finishSessionId, durationMin, completedCount)) {
                            popUpTo(Routes.WEEK_PLAN)
                        }
                    },
                    onNavigateToBugReport = { title, desc ->
                        navController.navigate(Routes.bugReport(title, desc))
                    }
                )
            }

            composable(Routes.POST_WORKOUT) {
                PostWorkoutScreen(
                    onComplete = {
                        navController.navigate(Routes.BOARD_BROWSER) {
                            popUpTo(Routes.BOARD_BROWSER) { inclusive = true }
                        }
                    },
                    onNavigateToBugReport = { title, desc ->
                        navController.navigate(Routes.bugReport(title, desc))
                    }
                )
            }

            composable(Routes.CLIMB_LOG) {
                ClimbLogScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToBodyStat = { navController.navigate(Routes.BODY_STAT) },
                    onNavigateToBugReport = { title, desc ->
                        navController.navigate(Routes.bugReport(title, desc))
                    }
                )
            }

            composable(Routes.BODY_STAT) {
                BodyStatScreen(
                    onNavigateBack = { navController.goBack() }
                )
            }

            composable(Routes.DATA_IMPORT) {
                DataImportScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToBugReport = { title, desc ->
                        navController.navigate(Routes.bugReport(title, desc))
                    }
                )
            }

            composable(Routes.DATA_EXPORT) {
                DataExportScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToBugReport = { title, desc ->
                        navController.navigate(Routes.bugReport(title, desc))
                    }
                )
            }

            composable(Routes.AURORA_MIGRATION) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "AuroraMigration",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.aurora.AuroraMigrationScreen(
                        onNavigateBack = { navController.goBack() },
                    )
                }
            }

            composable(Routes.MOONBOARD_CSV_IMPORT) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "MoonBoardCsvImport",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.moonboard.MoonBoardCsvImportScreen(
                        onNavigateBack = { navController.goBack() },
                        onNavigateToBugReport = { title, desc ->
                            navController.navigate(Routes.bugReport(title, desc))
                        },
                    )
                }
            }

            composable(Routes.STATS) {
                StatsScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToBugReport = { title, desc ->
                        navController.navigate(Routes.bugReport(title, desc))
                    }
                )
            }

            composable(Routes.EXERCISE_LIBRARY) {
                ExerciseLibraryScreen(
                    onNavigateBack = { navController.goBack() }
                )
            }

            // Training, body and fueling (FEAT-066..068)
            trainingGraph(navController)

            // Spray walls: the climber's own photographed wall (FEAT-078)
            sprayWallGraph(navController)

            composable(
                Routes.BOARD_BROWSER,
                // The browser and the climb detail are both expensive surfaces:
                // the former restores a catalogue list while the latter draws
                // hundreds of board placements.  Animating both during a pop
                // made low-memory phones compose/draw them concurrently and
                // blocked the main thread for seconds.  Restore the browser in
                // one frame instead; the forward navigation may still animate.
                popEnterTransition = { EnterTransition.None },
            ) {
                val (_, browserTourStep) = rememberBrowserTour()
                val drawerState = rememberDrawerState(DrawerValue.Closed)
                val drawerScope = rememberCoroutineScope()
                val sprayWallMenu: SprayWallMenuViewModel = hiltViewModel()
                val sprayWallsInMenu by sprayWallMenu.inMenu.collectAsStateWithLifecycle()
                // The drawer sheet only takes Back when it is handed the drawer
                // state; without this, Back with the menu open left the app.
                BackHandler(enabled = drawerState.isOpen) {
                    drawerScope.launch { drawerState.close() }
                }
                ModalNavigationDrawer(
                    drawerState = drawerState,
                    gesturesEnabled = menuGesturesEnabled(drawerState.isOpen, browserTourStep),
                    drawerContent = {
                        // Asked for only while the menu is open, as in Settings: the dot starts the community client.
                        val menuOpen by remember { derivedStateOf { drawerState.isOpen || drawerState.targetValue == DrawerValue.Open } }
                        val communityDot = menuOpen && hiltViewModel<com.cruxcoach.android.communityclient.CommunityDotViewModel>()
                            .dot.collectAsStateWithLifecycle().value
                        BrowserMainDrawer(sprayWalls = sprayWallsInMenu, communityDot = communityDot) { route ->
                            drawerScope.launch { drawerState.close() }
                            when {
                                route == Routes.BOARD_BROWSER -> Unit
                                // Training & nutrition: the area opens at Today; Nutrition is one of its tabs.
                                route == com.cruxcoach.android.ui.training.TrainingRoutes.TODAY ->
                                    navController.openTrainingArea(route)
                                else -> navController.navigate(route) { launchSingleTop = true }
                            }
                        }
                    },
                ) {
                    BoardBrowserScreen(
                        isMenuOpen = drawerState.isOpen,
                        onOpenMenu = { drawerScope.launch { drawerState.open() } },
                        onNavigateToClimb = { climbUuid, angle ->
                            navController.navigate(Routes.boardClimbDetail(climbUuid, angle))
                        },
                        onNavigateToSync = { navController.navigate(Routes.BOARD_SYNC) },
                        onNavigateToLogbook = { navController.navigate(Routes.BOARD_LOGBOOK) },
                        onNavigateToLists = { navController.navigate(Routes.BOARD_LISTS) },
                        onNavigateToSettings = { navController.navigate(Routes.SETTINGS) },
                        onNavigateToFilter = { navController.navigate(Routes.BOARD_FILTER) },
                        onNavigateToClimbCreator = { navController.navigate(Routes.climbCreator()) },
                        onNavigateToSetter = { pubkey ->
                            navController.navigate(Routes.setterDetail(pubkey))
                        },
                        onOpenYearReview = { year -> navController.navigate(Routes.yearReview(year)) },
                    )
                }
            }

            composable(
                Routes.BOARD_GAMES,
                arguments = listOf(
                    navArgument("climbUuid") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                    navArgument("angle") {
                        type = NavType.IntType
                        defaultValue = -1
                    },
                ),
            ) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "WallGames",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.board.games.WallGamesScreen(
                        onNavigateBack = { navController.goBack() },
                        onOpenCatalogues = { navController.navigate(Routes.CATALOGUE_SETTINGS) },
                    )
                }
            }

            composable(Routes.BOARD_MAP) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "BoardMap",
                    onNavigateBack = { navController.goBack() },
                ) {
                    MapScreen(
                        onNavigateBack = { navController.goBack() },
                        onNavigateToBoardBrowser = {
                            // popBackStack lands the user on the BoardBrowser
                            // already on the back stack. The browser's
                            // ViewModel re-reads board prefs that the Map
                            // screen wrote via applyBoardConfigForBrowse.
                            navController.popBackStack(Routes.BOARD_BROWSER, false)
                        },
                        onNavigateToBoardSync = { navController.navigate(Routes.BOARD_SYNC) },
                        onOpenSprayWall = { navController.navigate(SprayWallRoutes.wall(it)) { launchSingleTop = true } },
                        onNewSprayWall = { navController.navigate(SprayWallRoutes.new(it)) { launchSingleTop = true } },
                    )
                }
            }

            composable(
                Routes.CLIMB_CREATOR,
                arguments = listOf(
                    androidx.navigation.navArgument("forkUuid") {
                        type = androidx.navigation.NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                    androidx.navigation.navArgument("editUuid") {
                        type = androidx.navigation.NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
            ) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "ClimbEditor",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.board.creator.ClimbEditorScreen(
                        onBack = { navController.goBack() },
                        onPublished = { uuid -> navController.goBack() },
                        onNavigateToBoardBrowser = {
                            if (!navController.popBackStack(Routes.BOARD_BROWSER, false)) {
                                navController.navigate(Routes.BOARD_BROWSER) { launchSingleTop = true }
                            }
                        },
                        onNavigateToKilterSettings = {
                            navController.goBack()
                            navController.navigate(Routes.SETTINGS)
                        },
                        onNavigateToNostrProfile = {
                            navController.navigate(Routes.NOSTR_PROFILE)
                        },
                    )
                }
            }

            composable(Routes.BOARD_FILTER) { entry ->
                val parentEntry = remember(entry) {
                    navController.getBackStackEntry(Routes.BOARD_BROWSER)
                }
                val sharedVm: BoardBrowserViewModel = hiltViewModel(parentEntry)
                BoardFilterScreen(
                    viewModel = sharedVm,
                    onNavigateBack = { navController.goBack() }
                )
            }

            composable(Routes.BOARD_LOGBOOK) {
                BoardLogbookScreen(
                    onNavigateToClimb = { climbUuid, angle ->
                        navController.navigate(Routes.boardClimbDetail(climbUuid, angle))
                    },
                    onNavigateToSync = { navController.navigate(Routes.BOARD_SYNC) },
                    onNavigateBack = { navController.goBack() },
                    onOpenYearReview = { year -> navController.navigate(Routes.yearReview(year)) },
                )
            }

            composable(
                Routes.YEAR_REVIEW,
                arguments = listOf(navArgument(com.cruxcoach.android.ui.yearreview.YearReviewViewModel.ARG_YEAR) { type = NavType.IntType }),
            ) {
                com.cruxcoach.android.ui.yearreview.YearReviewScreen(onClose = { navController.goBack() })
            }

            composable(
                Routes.BOARD_CLIMB_DETAIL,
                arguments = listOf(navArgument("author") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }),
                // Pair with BOARD_BROWSER's no-animation pop enter.  Disposing
                // the photo-backed board renderer immediately prevents it from
                // competing with the restored LazyColumn on constrained OEMs.
                popExitTransition = { ExitTransition.None },
            ) {
                PerfLogger.navMilestone("BOARD_CLIMB_DETAIL composable entered")
                BoardClimbDetailScreen(
                    onNavigateBack = {
                        PerfLogger.navStart("BoardClimbDetail", "BoardBrowser(back)")
                        navController.goBack()
                    },
                    onNavigateToBoardBrowser = {
                        if (!navController.popBackStack(Routes.BOARD_BROWSER, false)) {
                            navController.navigate(Routes.BOARD_BROWSER) { launchSingleTop = true }
                        }
                    },
                    onNavigateToClimb = { uuid, angle ->
                        navController.navigate(Routes.boardClimbDetail(uuid, angle)) {
                            popUpTo(Routes.BOARD_CLIMB_DETAIL) { inclusive = true }
                        }
                    },
                    onNavigateToFork = { uuid ->
                        navController.navigate(Routes.climbCreator(forkUuid = uuid))
                    },
                    onNavigateToEdit = { uuid ->
                        navController.navigate(Routes.climbCreator(editUuid = uuid))
                    },
                    onNavigateToBugReport = { title, desc ->
                        navController.navigate(Routes.bugReport(title, desc))
                    },
                    onNavigateToSetter = { pubkey ->
                        navController.navigate(Routes.setterDetail(pubkey))
                    },
                    onNavigateToGames = { uuid, angle ->
                        navController.navigate(Routes.boardGames(uuid, angle))
                    },
                )
            }

            composable(Routes.BOARD_SYNC) {
                BoardSyncScreen(
                    // Back instead of navigate-to-BoardBrowser: the
                    // BoardSync screen is reached from two very different
                    // places — Settings (where "Go to browser" makes sense
                    // but isn't critical) and the Onboarding Step 1 (where
                    // a hard jump to BoardBrowser would silently skip the
                    // remaining onboarding steps). Going back unconditionally
                    // returns the user to whichever screen launched them.
                    onSyncComplete = { navController.goBack() },
                    onNavigateBack = { navController.goBack() },
                    onNavigateToBugReport = { title, desc ->
                        navController.navigate(Routes.bugReport(title, desc))
                    }
                )
            }

            composable(Routes.BOARD_LISTS) {
                BoardListsScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToListDetail = { listId ->
                        navController.navigate(Routes.boardListDetail(listId))
                    },
                    onNavigateToSetters = {
                        navController.navigate(Routes.SETTERS_LIST)
                    },
                    onNavigateToMyClimbs = {
                        navController.navigate(Routes.MY_KILTER_CLIMBS)
                    },
                    // History stays reachable from "Meine Listen" (the list icon);
                    // only the top-bar Verlauf shortcut was removed.
                    onNavigateToHistory = {
                        navController.navigate(Routes.BOARD_LOGBOOK_HISTORY)
                    },
                    onNavigateToGenerator = {
                        navController.navigate(Routes.PLAYLIST_GENERATOR)
                    },
                )
            }

            composable(Routes.BOARD_LOGBOOK_HISTORY) {
                BoardClimbHistoryScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToClimb = { uuid, angle ->
                        navController.navigate(Routes.boardClimbDetail(uuid, angle))
                    },
                )
            }

            composable(Routes.BOARD_LIST_DETAIL) {
                BoardListDetailScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToClimb = { climbUuid, angle ->
                        navController.navigate(Routes.boardClimbDetail(climbUuid, angle))
                    },
                    onNavigateToPlaybackPlan = { listId ->
                        navController.navigate(Routes.playlistDetail(listId))
                    },
                    onPlayed = {
                        navController.navigate(Routes.PLAYLIST_PLAYER) {
                            launchSingleTop = true
                        }
                    },
                )
            }

            composable(Routes.PLAYLIST_DETAIL) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "PlaylistDetail",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.playlist.PlaylistDetailScreen(
                        onNavigateBack = { navController.goBack() },
                        onNavigateToClimb = { climbUuid, angle ->
                            navController.navigate(Routes.boardClimbDetail(climbUuid, angle))
                        },
                        onNavigateToBrowser = {
                            if (!navController.popBackStack(Routes.BOARD_BROWSER, false)) {
                                navController.navigate(Routes.BOARD_BROWSER) { launchSingleTop = true }
                            }
                        },
                        // The training-plan editor can also start directly.
                        onPlayed = {
                            navController.navigate(Routes.PLAYLIST_PLAYER) {
                                launchSingleTop = true
                            }
                        },
                    )
                }
            }

            composable(Routes.PLAYLIST_PLAYER) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "PlaylistPlayer",
                    onNavigateBack = { navController.goBack() },
                ) {
                    val playerViewModel:
                        com.cruxcoach.android.ui.playlist.PlaylistPlayerViewModel = hiltViewModel()
                    // The player's "sharing blocked" banner offers to turn
                    // Bluetooth on. Without this launcher the button fell back
                    // to the parameter's empty default and swallowed every tap.
                    val btEnableLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.StartActivityForResult()
                    ) { /* the coordinator picks the adapter change up by itself */ }
                    val sharingPermissionLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestMultiplePermissions()
                    ) {
                        // A runtime-permission grant emits no Bluetooth adapter
                        // event. Retry explicitly; otherwise a promoted host
                        // remains local-only and the Allow button appears to do
                        // nothing even though Android granted the permission.
                        if (com.cruxcoach.android.ble.BlePermissionHelper
                                .hasAdvertisingPermission(context) &&
                            com.cruxcoach.android.ble.BlePermissionHelper
                                .hasConnectionPermission(context)
                        ) {
                            playerViewModel.retrySharing()
                        }
                    }
                    com.cruxcoach.android.ui.playlist.PlaylistPlayerScreen(
                        onNavigateBack = { navController.goBack() },
                        onNavigateToClimb = { climbUuid, angle ->
                            navController.navigate(Routes.boardClimbDetail(climbUuid, angle))
                        },
                        onNavigateToSetter = { pubkey ->
                            navController.navigate(Routes.setterDetail(pubkey))
                        },
                        onNavigateToBrowser = {
                            navController.navigate(Routes.BOARD_BROWSER) {
                                popUpTo(Routes.BOARD_BROWSER) { inclusive = false }
                                launchSingleTop = true
                            }
                        },
                        onEnableBluetooth = {
                            btEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                        },
                        onRequestSharingPermission = {
                            sharingPermissionLauncher.launch(
                                com.cruxcoach.android.ble.BlePermissionHelper
                                    .getSessionHostingPermissions()
                            )
                        },
                        viewModel = playerViewModel,
                    )
                }
            }

            composable(Routes.PLAYLIST_IMPORT) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "PlaylistImport",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.playlist.PlaylistImportScreen(
                        onImported = { listId ->
                            navController.navigate(Routes.boardListDetail(listId)) {
                                // Import is one-shot: back from the list must
                                // not re-import.
                                popUpTo(Routes.PLAYLIST_IMPORT) { inclusive = true }
                            }
                        },
                        onNavigateBack = { navController.goBack() },
                    )
                }
            }

            composable(
                Routes.PLAYLIST_GENERATOR_PATTERN,
                arguments = listOf(
                    navArgument("type") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("minutes") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "PlaylistGenerator",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.playlist.PlaylistGeneratorScreen(
                        onNavigateBack = { navController.goBack() },
                        onNavigateToPlaylist = { listId ->
                            navController.navigate(Routes.boardListDetail(listId)) {
                                // Generator is a one-shot wizard: leaving it on the
                                // back stack would re-generate on back-press.
                                popUpTo(Routes.BOARD_LISTS)
                            }
                        },
                    )
                }
            }

            composable(Routes.PAINTBOX) {
                com.cruxcoach.android.ui.paintbox.PaintBoxScreen(
                    onBack = { navController.goBack() },
                    onDownloadBoards = { navController.navigate(Routes.CATALOGUE_SETTINGS) },
                )
            }

            listOf(Routes.SETTINGS, Routes.BACKUP_SETTINGS, Routes.SUPPORT_SETTINGS, Routes.CATALOGUE_SETTINGS).forEach { settingsRoute ->
                composable(settingsRoute) {
                    var showPaymentSheet by remember { mutableStateOf(false) }
                    val paymentViewModel: PaymentViewModel = hiltViewModel()
                    val paymentState by paymentViewModel.state.collectAsStateWithLifecycle()
                    val context = LocalContext.current
                    val communityDot = hiltViewModel<com.cruxcoach.android.communityclient.CommunityDotViewModel>()
                        .dot.collectAsStateWithLifecycle().value

                    SettingsScreen(
                        startPage = when (settingsRoute) {
                            Routes.BACKUP_SETTINGS -> SettingsPage.BACKUP
                            Routes.SUPPORT_SETTINGS -> SettingsPage.SUPPORT
                            Routes.CATALOGUE_SETTINGS -> SettingsPage.CATALOGUES
                            else -> null
                        },
                        onNavigateBack = { navController.goBack() },
                        onNavigateToProfile = { navController.navigate(Routes.PROFILE_ASSESSMENT) },
                        onNavigateToAppShare = { navController.navigate(Routes.APP_SHARE) },
                        onNavigateToLicenses = { navController.navigate(Routes.LICENSES) },
                        onNavigateToHoldTypeReview = { navController.navigate(Routes.HOLD_TYPE_REVIEW) },
                        onNavigateToHoldTypeCheck = { navController.navigate(Routes.HOLD_TYPE_CHECK) },
                        onNavigateToPaintBox = { navController.navigate(Routes.PAINTBOX) },
                        onNavigateToImport = { navController.navigate(Routes.DATA_IMPORT) },
                        onNavigateToExport = { navController.navigate(Routes.DATA_EXPORT) },
                        onNavigateToAuroraMigration = { navController.navigate(Routes.AURORA_MIGRATION) },
                        onNavigateToMoonBoardCsvImport = { navController.navigate(Routes.MOONBOARD_CSV_IMPORT) },
                        onNavigateToChat = { navController.navigate(Routes.DEV_CHAT) },
                        onNavigateToAnnouncements = { navController.navigate(Routes.ANNOUNCEMENTS) },
                        onNavigateToBugReports = { navController.navigate(Routes.BUG_REPORT_LIST) },
                        onReportKilterUpload = { description ->
                            navController.navigate(
                                Routes.bugReport(
                                    context.getString(com.cruxcoach.android.R.string.kilter_upload_report_title),
                                    description,
                                    attachKilterDiagnostics = description.isNotEmpty(),
                                ),
                            )
                        },
                        onNavigateToFeatureRequests = { navController.navigate(Routes.FEATURE_REQUEST_LIST) },
                        onNavigateToCrashReports = { navController.navigate(Routes.CRASH_REPORT_LIST) },
                        onNavigateToKeyManagement = { navController.navigate(Routes.KEY_MANAGEMENT) },
                        onNavigateToNostrProfile = { navController.navigate(Routes.NOSTR_PROFILE) },
                        onNavigateToTrainingSettings = {
                            navController.navigate(com.cruxcoach.android.ui.training.TrainingRoutes.ATHLETE_SETTINGS) { launchSingleTop = true }
                        },
                        onNavigateToCommunity = { navController.navigate(Routes.community()) { launchSingleTop = true } },
                        communityDot = communityDot,
                        onDonateClick = {
                            paymentViewModel.initForDonation(NostrConfig.DEV_PUBKEY)
                            showPaymentSheet = true
                        },
                    )

                    SettingsPaymentDialogs(
                        showPaymentSheet = showPaymentSheet,
                        onDismissSheet = { showPaymentSheet = false },
                        paymentViewModel = paymentViewModel,
                        paymentState = paymentState,
                        context = context
                    )
                }

            }

            composable(Routes.PROFILE_ASSESSMENT) {
                ProfileAssessmentScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToAssessment = { navController.navigate(Routes.ASSESSMENT) }
                )
            }

            composable(Routes.LICENSES) {
                LicensesScreen(onNavigateBack = { navController.goBack() })
            }

            // #63: hold-type review and label check, reachable only from the settings of test builds.
            composable(Routes.HOLD_TYPE_REVIEW) {
                com.cruxcoach.android.ui.holdtypes.HoldReviewScreen(onNavigateBack = { navController.goBack() })
            }
            composable(Routes.HOLD_TYPE_CHECK) {
                com.cruxcoach.android.ui.holdtypes.HoldCheckScreen(onNavigateBack = { navController.goBack() })
            }

            composable(Routes.APP_SHARE) {
                AppShareScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToBugReport = { title, desc ->
                        navController.navigate(Routes.bugReport(title, desc))
                    }
                )
            }

            composable(Routes.ASSESSMENT) {
                AssessmentScreen(
                    onSave = { navController.goBack() },
                    onNavigateBack = { navController.goBack() }
                )
            }

            composable(Routes.COMMUNITY) {
                com.cruxcoach.android.communityclient.CommunityHomeScreen(
                    onNavigateBack = { navController.goBack() },
                    onOpenRoom = { id, type -> navController.navigate(Routes.communityRoom(id, type)) },
                    onOpenSearch = { navController.navigate(Routes.communitySearch()) },
                    onSetUpAmber = { navController.navigate(Routes.KEY_MANAGEMENT) },
                )
            }
            composable(
                Routes.COMMUNITY_SEARCH,
                arguments = listOf(navArgument("room") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) {
                com.cruxcoach.android.communityclient.CommunitySearchScreen(
                    onNavigateBack = { navController.goBack() },
                    onOpenRoom = { id, type, focus -> navController.navigate(Routes.communityRoom(id, type, focus)) },
                    onOpenThread = { id, type, root -> navController.navigate(Routes.communityThread(id, type, root)) },
                )
            }
            composable(
                Routes.COMMUNITY_ROOM,
                arguments = listOf(navArgument("focus") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) {
                com.cruxcoach.android.communityclient.CommunityRoomScreen(
                    onNavigateBack = { navController.goBack() },
                    onOpenThread = { id, type, root -> navController.navigate(Routes.communityThread(id, type, root)) },
                    onOpenRoom = { id, type, focus -> navController.navigate(Routes.communityRoom(id, type, focus)) },
                    onOpenSearch = { id -> navController.navigate(Routes.communitySearch(id)) },
                )
            }
            composable(Routes.COMMUNITY_THREAD) {
                com.cruxcoach.android.communityclient.CommunityThreadScreen(
                    onNavigateBack = { navController.goBack() },
                    onOpenThread = { id, type, root -> navController.navigate(Routes.communityThread(id, type, root)) },
                    onOpenRoom = { id, type, focus ->
                        // The room the thread was opened from is right below: back to it, where it was.
                        val below = navController.previousBackStackEntry
                        if (focus == null && below?.destination?.route == Routes.COMMUNITY_ROOM && below.arguments?.getString("channelId") == id) {
                            navController.goBack()
                        } else {
                            navController.navigate(Routes.communityRoom(id, type, focus))
                        }
                    },
                )
            }

            composable(Routes.DEV_CHAT) {
                DevChatScreen(
                    onNavigateBack = { navController.goBack() }
                )
            }

            composable(Routes.BUG_REPORT) { backStackEntry ->
                val initialTitle = backStackEntry.arguments?.getString("title") ?: ""
                val initialDescription = backStackEntry.arguments?.getString("description") ?: ""
                BugReportScreen(
                    onNavigateBack = { navController.goBack() },
                    onOpenCommunity = { navController.navigate(Routes.community()) { launchSingleTop = true } },
                    initialTitle = initialTitle,
                    initialDescription = initialDescription,
                    initialAttachDiagnostics = backStackEntry.arguments?.getString("kilterDiagnostics") == "1",
                )
            }

            composable(Routes.BUG_REPORT_LIST) {
                BugReportListScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToThread = { eventId ->
                        navController.navigate(Routes.messageThread(eventId))
                    },
                    onNavigateToForm = { navController.navigate(Routes.bugReport()) }
                )
            }

            composable(Routes.FEATURE_REQUEST) {
                FeatureRequestScreen(
                    onNavigateBack = { navController.goBack() },
                    onOpenCommunity = { navController.navigate(Routes.community()) { launchSingleTop = true } },
                )
            }

            composable(Routes.FEATURE_REQUEST_LIST) {
                FeatureRequestListScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToThread = { eventId ->
                        navController.navigate(Routes.messageThread(eventId))
                    },
                    onNavigateToForm = { navController.navigate(Routes.FEATURE_REQUEST) }
                )
            }

            composable(Routes.ANNOUNCEMENTS) {
                AnnouncementsScreen(
                    onNavigateBack = { navController.goBack() }
                )
            }

            composable(Routes.CRASH_REPORT_LIST) {
                CrashReportListScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToThread = { eventId ->
                        navController.navigate(Routes.messageThread(eventId))
                    }
                )
            }

            composable(Routes.MESSAGE_THREAD) { backStackEntry ->
                val eventId = backStackEntry.arguments?.getString("eventId") ?: ""
                MessageThreadScreen(
                    eventId = eventId,
                    onNavigateBack = { navController.goBack() }
                )
            }

            composable(Routes.KEY_MANAGEMENT) {
                KeyManagementScreen(
                    onNavigateBack = { navController.goBack() },
                    onNavigateToImport = { navController.navigate(Routes.KEY_IMPORT) },
                    onNavigateToBackup = { navController.navigate(Routes.BACKUP_SETTINGS) }
                )
            }

            composable(Routes.KEY_IMPORT) {
                KeyImportScreen(
                    onNavigateBack = { navController.goBack() }
                )
            }

            composable(Routes.NOSTR_PROFILE) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "NostrProfile",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.settings.NostrProfileScreen(
                        onNavigateBack = { navController.goBack() }
                    )
                }
            }

            composable(
                Routes.SETTER_DETAIL,
                arguments = listOf(
                    androidx.navigation.navArgument("setterPubkey") { type = androidx.navigation.NavType.StringType }
                ),
            ) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "SetterDetail",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.community.SetterDetailScreen(
                        onNavigateBack = { navController.goBack() },
                        onClimbClick = { uuid, angle ->
                            navController.navigate(Routes.boardClimbDetail(uuid, angle))
                        },
                    )
                }
            }

            composable(Routes.SETTERS_LIST) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "SettersList",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.community.SettersListScreen(
                        onNavigateBack = { navController.goBack() },
                        onSetterClick = { pubkey ->
                            navController.navigate(Routes.setterDetail(pubkey))
                        },
                    )
                }
            }

            composable(Routes.MY_KILTER_CLIMBS) {
                com.cruxcoach.android.ui.common.ScreenErrorBoundary(
                    screenName = "MyKilterClimbs",
                    onNavigateBack = { navController.goBack() },
                ) {
                    com.cruxcoach.android.ui.community.MyKilterClimbsScreen(
                        onNavigateBack = { navController.goBack() },
                        onClimbClick = { uuid, angle ->
                            navController.navigate(Routes.boardClimbDetail(uuid, angle))
                        },
                    )
                }
            }

        }
    }
    // Sibling of the Scaffold so the dialog overlays whatever is on screen.
    // The host's ViewModel keeps the queue empty during fresh-install
    // onboarding; only upgrading users see anything.
    WhatsNewHost(
        onNavigateToKeyManagement = { navController.navigate(Routes.KEY_MANAGEMENT) },
        onNavigateToAuroraMigration = { navController.navigate(Routes.AURORA_MIGRATION) },
        onNavigateToBoardMap = { navController.navigate(Routes.BOARD_MAP) },
        onNavigateToSettings = { navController.navigate(Routes.SETTINGS) },
        onNavigateToMoonBoardImport = {
            navController.navigate(Routes.MOONBOARD_CSV_IMPORT) { launchSingleTop = true }
        },
        onNavigateToCommunity = { navController.navigate(Routes.community()) { launchSingleTop = true } },
    )
    } // CompositionLocalProvider
}

/**
 * [sprayWalls]: whether their entry is there ([SprayWallFeature.inMenu]). [wallGames]: the same for the wall games
 * ([com.cruxcoach.android.ui.board.games.WallGamesFeature]). [communityDot]: unread messages in the community.
 */
@Composable
internal fun BrowserMainDrawer(
    sprayWalls: Boolean = SprayWallFeature.enabled,
    wallGames: Boolean = com.cruxcoach.android.ui.board.games.WallGamesFeature.enabled,
    communityDot: Boolean = false,
    onSelect: (String) -> Unit,
) {
    val (tour, _) = rememberBrowserTour()
    ModalDrawerSheet {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(16.dp))
            Text(stringResource(com.cruxcoach.android.R.string.main_menu_title),
                Modifier.padding(horizontal = 28.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            val entries = listOf(
                Triple(Routes.BOARD_BROWSER, com.cruxcoach.android.R.string.board_browser_nav_board, "menu_board"),
                Triple(Routes.BOARD_MAP, com.cruxcoach.android.R.string.main_menu_board_map, "menu_board_map"),
                // One entry for training and nutrition (owner 2026-10-10): both lead into the same area,
                // whose tab bar (Today, Training, Nutrition, Progress) organises the rest.
                Triple(com.cruxcoach.android.ui.training.TrainingRoutes.TODAY, com.cruxcoach.android.R.string.tr_nav_training_nutrition, "menu_today"),
                Triple(Routes.COMMUNITY, com.cruxcoach.android.R.string.settings_page_community, "menu_community"),
                Triple(Routes.boardGames(), com.cruxcoach.android.R.string.wall_games_title, "menu_wall_games").takeIf { wallGames },
                Triple(SprayWallRoutes.LIST, com.cruxcoach.android.R.string.spray_walls_title, "menu_spray_walls").takeIf { sprayWalls },
            ).filterNotNull()
            entries.forEach { (route, label, tag) ->
                NavigationDrawerItem(
                    icon = {
                        Icon(when (route) {
                            Routes.BOARD_MAP -> Icons.Default.Map
                            com.cruxcoach.android.ui.training.TrainingRoutes.TODAY -> Icons.Default.FitnessCenter
                            Routes.BOARD_BROWSER -> Icons.Default.DeveloperBoard
                            Routes.COMMUNITY -> Icons.Default.Groups
                            Routes.boardGames() -> Icons.Default.SportsEsports
                            SprayWallRoutes.LIST -> Icons.Default.Wallpaper
                            else -> Icons.Default.FitnessCenter
                        }, null)
                    },
                    label = { Text(stringResource(label)) }, selected = route == Routes.BOARD_BROWSER,
                    // Training and nutrition ship as a beta in 0.2.5 (owner 2026-11-26): the menu says so.
                    badge = if (route == Routes.COMMUNITY && communityDot) {
                        {
                            val unread = stringResource(com.cruxcoach.android.R.string.community_settings_unread)
                            Box(
                                Modifier.size(10.dp)
                                    .background(com.cruxcoach.android.ui.theme.OrangeAccent, androidx.compose.foundation.shape.CircleShape)
                                    .semantics { contentDescription = unread }
                                    .testTag("menu_community_dot"),
                            )
                        }
                    } else if (route == com.cruxcoach.android.ui.training.TrainingRoutes.TODAY) {
                        {
                            Surface(
                                color = com.cruxcoach.android.ui.theme.OrangeAccent.copy(alpha = 0.16f),
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(50),
                                modifier = Modifier.testTag("menu_today_beta"),
                            ) {
                                Text(
                                    stringResource(com.cruxcoach.android.R.string.main_menu_beta),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                    color = com.cruxcoach.android.ui.theme.CruxCoachDesign.colors.onBrandAccentContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    } else null,
                    onClick = { onSelect(route) },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding).testTag(tag),
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            NavigationDrawerItem(icon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                label = { Text(stringResource(com.cruxcoach.android.R.string.tour_replay)) },
                selected = false, onClick = { tour.start(replay = true); onSelect(Routes.BOARD_BROWSER) },
                modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding).testTag("board_tour_replay"))
        }
    }
}

/**
 * Auto-starting CruxRelay is the first flow that may need ADVERTISE after the
 * user already granted SCAN/CONNECT. Surface the platform dialog at that exact
 * point and retry once permission is granted; never make the user hunt through
 * Android settings and never request unrelated Nearby permissions.
 */
@Composable
private fun CruxRelayAdvertisingPermissionEffect(relayManager: CruxRelayManager) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val context = LocalContext.current
    val relayState by relayManager.state.collectAsStateWithLifecycle()
    var handledFailure by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) relayManager.requestEnable()
    }
    val missing = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.BLUETOOTH_ADVERTISE,
    ) != PackageManager.PERMISSION_GRANTED
    val permissionFailure = relayState.error == RelayError.ADVERTISE_FAILED &&
        relayState.errorDetail == "no permission" && !relayState.pendingDisclosure

    LaunchedEffect(permissionFailure, missing) {
        if (!permissionFailure) handledFailure = null
        if (permissionFailure && missing && handledFailure != relayState.errorDetail) {
            handledFailure = relayState.errorDetail
            launcher.launch(BlePermissionHelper.getAdvertisingPermissions().single())
        }
    }
}

/** Fallback only: the connection sheet shows the disclosure inline and takes the consent
 * there. This dialog remains for a manual start from a surface without that card. */
@Composable
private fun CruxRelayDisclosureEffect(relayManager: CruxRelayManager) {
    val relayState by relayManager.state.collectAsStateWithLifecycle()
    if (!relayState.pendingDisclosure) return
    AlertDialog(
        onDismissRequest = relayManager::dismissDisclosure,
        modifier = Modifier.testTag("relay_disclosure_dialog"),
        title = { Text(stringResource(com.cruxcoach.android.R.string.relay_disclosure_title)) },
        text = { Text(stringResource(com.cruxcoach.android.R.string.relay_disclosure_text)) },
        confirmButton = {
            Button(onClick = relayManager::confirmDisclosureAndEnable) {
                Text(stringResource(com.cruxcoach.android.R.string.relay_disclosure_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = relayManager::dismissDisclosure) {
                Text(stringResource(com.cruxcoach.android.R.string.action_cancel))
            }
        },
    )
}

/** Isolated composable for wake lock — reads navBackStackEntry without recomposing parent. */
@Composable
private fun WakeLockEffect(navController: NavHostController, startViewModel: StartViewModel) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val keepScreenOnSetting by startViewModel.keepScreenOn.collectAsStateWithLifecycle(initialValue = false)
    val keepScreenOn = keepScreenOnSetting && currentRoute in wakeLockRoutes

    val activity = LocalActivity.current
    DisposableEffect(keepScreenOn) {
        if (keepScreenOn) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}

/** Isolated composable for bottom nav — reads navBackStackEntry without recomposing parent. */
@Composable
private fun CruxCoachBottomBar(navController: NavHostController) {
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val showBottomBar = currentRoute in bottomBarRoutes

    AnimatedVisibility(
        visible = showBottomBar,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
    ) {
    NavigationBar {
        bottomNavItems.forEach { item ->
            val selected = navBackStackEntry?.destination?.hierarchy?.any {
                it.route == item.route
            } == true

            val navTestTag = when (item.route) {
                Routes.BOARD_BROWSER -> "nav_board"
                Routes.DASHBOARD -> "nav_training"
                Routes.CLIMB_LOG -> "nav_boulder"
                Routes.STATS -> "nav_stats"
                else -> ""
            }

            NavigationBarItem(
                selected = selected,
                onClick = {
                    if (!selected) {
                        navController.navigate(item.route) {
                            popUpTo(Routes.BOARD_BROWSER) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                },
                icon = { Icon(item.icon, contentDescription = item.label) },
                label = { Text(item.label) },
                modifier = Modifier.testTag(navTestTag)
            )
        }
    }
    } // AnimatedVisibility
}
