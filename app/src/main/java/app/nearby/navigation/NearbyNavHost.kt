package app.nearby.navigation

import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import com.baniantree.lang.tr
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.nearby.core.data.repository.AuthState
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.feature.activity.ActivityDetailScreen
import app.nearby.feature.community.*
import app.nearby.feature.create.*
import app.nearby.feature.event.AttendeesScreen
import app.nearby.feature.event.EventDetailScreen
import app.nearby.feature.explore.ExploreScreen
import app.nearby.feature.home.HomeScreen
import app.nearby.feature.home.SeeAllScreen
import app.nearby.feature.messages.ChatScreen
import app.nearby.feature.messages.InboxScreen
import app.nearby.feature.onboarding.*
import app.nearby.feature.profile.*
import app.nearby.feature.search.*
import app.nearby.feature.settings.*
import app.nearby.platform.DeepLink

private data class Tab(val route: Any, val label: String, val icon: ImageVector, val selectedIcon: ImageVector)
private val tabs = listOf(
    Tab(HomeTab, "Home", Icons.Outlined.Home, Icons.Filled.Home),
    Tab(ExploreTab, "Explore", Icons.Outlined.Explore, Icons.Filled.Explore),
    Tab(CreateTab, "Create", Icons.Outlined.Add, Icons.Filled.Add),
    Tab(CommunitiesTab, "Communities", Icons.Outlined.Groups, Icons.Filled.Groups),
    Tab(ProfileTab, "Profile", Icons.Outlined.Person, Icons.Filled.Person),
)

@Composable
fun NearbyNavHost(authState: AuthState, onboardingDone: Boolean, isPremium: Boolean, deepLink: DeepLink?, onDeepLinkHandled: () -> Unit) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val entry by nav.currentBackStackEntryAsState()
    val dest = entry?.destination
    val showBar = tabs.any { t -> dest?.hierarchy?.any { it.hasRoute(t.route::class) } == true }
    val signedIn = authState is AuthState.SignedIn
    val navigate: (Any) -> Unit = { route -> if (tabs.any { it.route == route }) nav.toTab(route) else nav.navigate(route) { launchSingleTop = true } }
    val back: () -> Unit = { if (!nav.popBackStack()) nav.toTab(HomeTab) }

    val start: Any = remember {
        when (authState) {
            is AuthState.SignedIn -> HomeTab
            is AuthState.NeedsProfile -> ProfileSetup
            else -> Welcome
        }
    }
    // Auth transitions after start: sign-out / account deletion clears the stack.
    LaunchedEffect(authState::class) {
        when (authState) {
            AuthState.SignedOut -> if (dest != null && dest.hierarchy.none { it.hasRoute(Welcome::class) || it.hasRoute(SignUp::class) || it.hasRoute(PhoneAuth::class) ||
                    it.hasRoute(Intro::class) || it.hasRoute(Interests::class) || it.hasRoute(LocationPermission::class) || it.hasRoute(ManualCity::class) })
                nav.navigate(Welcome) { popUpTo(0) { inclusive = true } }
            is AuthState.NeedsProfile -> if (dest?.hasRoute(ProfileSetup::class) != true) nav.navigate(ProfileSetup) { popUpTo(0) { inclusive = true } }
            else -> Unit
        }
    }
    LaunchedEffect(deepLink, signedIn) {
        if (deepLink != null && signedIn) {
            when (deepLink) {
                is DeepLink.Event -> nav.navigate(EventDetailRoute(deepLink.id)); is DeepLink.Activity -> nav.navigate(ActivityDetailRoute(deepLink.id))
                is DeepLink.Community -> nav.navigate(CommunityDetailRoute(deepLink.id)); is DeepLink.User -> nav.navigate(UserProfileRoute(deepLink.id))
                is DeepLink.Chat -> nav.navigate(ChatRoute(deepLink.id)); is DeepLink.Invite -> Unit
            }
            onDeepLinkHandled()
        }
    }
    val goHome: () -> Unit = { nav.navigate(HomeTab) { popUpTo(0) { inclusive = true } } }

    Scaffold(containerColor = NearbyTheme.colors.background, snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = if (showBar) 80.dp else 0.dp)) },
        contentWindowInsets = WindowInsets(0)) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            NavHost(nav, startDestination = start,
                enterTransition = { fadeIn(tween(220)) + slideInHorizontally(tween(260)) { it / 12 } },
                exitTransition = { fadeOut(tween(180)) },
                popEnterTransition = { fadeIn(tween(220)) },
                popExitTransition = { fadeOut(tween(180)) + slideOutHorizontally(tween(260)) { it / 12 } }) {

                // ---------------- onboarding & auth (one shared ViewModel for the whole flow)
                composable<Welcome> { WelcomeScreen(onGetStarted = { nav.navigate(Intro) }, onLogin = { nav.navigate(SignUp(login = true)) }) }
                composable<Intro> { IntroScreen { nav.navigate(LocationPermission) } }
                composable<LocationPermission> { val vm: OnboardingViewModel = sharedVm(nav)
                    LocationPermissionScreen(vm, onContinue = { nav.navigate(Interests) }, onManual = { nav.navigate(ManualCity()) }) }
                composable<ManualCity> { e ->
                    val fromSettings = e.toRoute<ManualCity>().fromSettings
                    val vm: OnboardingViewModel = if (fromSettings) hiltViewModel() else sharedVm(nav)
                    ManualCityScreen(vm, onBack = back, onPicked = { if (fromSettings) back() else nav.navigate(Interests) })
                }
                composable<Interests> { InterestsScreen(sharedVm(nav)) { nav.navigate(SignUp()) } }
                composable<SignUp> { e ->
                    val login = e.toRoute<SignUp>().login
                    val vm: OnboardingViewModel = sharedVm(nav)
                    SignUpScreen(vm, login, onPhone = { nav.navigate(PhoneAuth) }, onSignedIn = { needsProfile -> if (needsProfile) nav.navigate(ProfileSetup) { popUpTo(0) { inclusive = true } } else { vm.finishWithExistingProfile(); goHome() } },
                        onSwitch = { nav.navigate(SignUp(!login)) { popUpTo<SignUp> { inclusive = true } } }, onBack = back)
                }
                composable<PhoneAuth> { val vm: OnboardingViewModel = sharedVm(nav)
                    PhoneAuthScreen(vm, back) { needsProfile -> if (needsProfile) nav.navigate(ProfileSetup) { popUpTo(0) { inclusive = true } } else { vm.finishWithExistingProfile(); goHome() } } }
                composable<ProfileSetup> { ProfileSetupScreen(sharedVm(nav), onDone = goHome) }

                // ---------------- tabs
                composable<HomeTab> { HomeScreen(navigate, snackbar, isPremium) }
                composable<ExploreTab> { ExploreScreen(navigate, snackbar) }
                composable<CreateTab> { CreateHubScreen(navigate, isPremium) }
                composable<CommunitiesTab> { CommunitiesScreen(navigate, snackbar) }
                composable<ProfileTab> { ProfileScreen(navigate, null) }

                // ---------------- details
                composable<EventDetailRoute> { EventDetailScreen(back, navigate) }
                composable<AttendeesRoute> { AttendeesScreen(back, navigate) }
                composable<CheckInRoute> { app.nearby.feature.event.CheckInScreen(back, navigate) }
                composable<MyTicketsRoute> { app.nearby.feature.event.MyTicketsScreen(back, navigate) }
                composable<ActivityDetailRoute> { ActivityDetailScreen(back, navigate) }
                composable<CommunityDetailRoute> { CommunityDetailScreen(back, navigate) }
                composable<MembersRoute> { MembersScreen(back, navigate) }
                composable<PostComposerRoute> { e -> val r = e.toRoute<PostComposerRoute>()
                    PostComposerScreen(back, onSwitchToPoll = { nav.navigate(PostComposerRoute(r.communityId, poll = true)) { popUpTo<PostComposerRoute> { inclusive = true } } }) }
                composable<UserProfileRoute> { ProfileScreen(navigate, back) }
                composable<FollowListRoute> { FollowListScreen(back, navigate) }
                composable<EditProfileRoute> { EditProfileScreen(back) }
                composable<SavedRoute> { SavedScreen(back, navigate) }
                composable<MyContentRoute> { MyContentScreen(back, navigate) }
                composable<SeeAllRoute> { SeeAllScreen(back, navigate) }
                composable<SearchRoute> { SearchScreen(back, navigate) }
                composable<NotificationsRoute> { NotificationsScreen(back, navigate) }
                composable<InboxRoute> { InboxScreen(back, navigate) }
                composable<ChatRoute> { ChatScreen(back, navigate) }
                composable<InviteRoute> { InviteScreen(back) }

                // ---------------- create / edit
                composable<CreateEventRoute> { CreateEventScreen(back, onSaved = { id -> nav.navigate(EventDetailRoute(id)) { popUpTo<CreateEventRoute> { inclusive = true } } }, navigate) }
                composable<CreateActivityRoute> { CreateActivityScreen(back, onSaved = { id -> nav.navigate(ActivityDetailRoute(id)) { popUpTo<CreateActivityRoute> { inclusive = true } } }) }
                composable<CreateCommunityRoute> { CreateCommunityScreen(back, onSaved = { id -> nav.navigate(CommunityDetailRoute(id)) { popUpTo<CreateCommunityRoute> { inclusive = true } } }) }

                // ---------------- settings & monetization
                composable<SettingsRoute> { SettingsScreen(back, navigate, onSignedOut = { nav.navigate(Welcome) { popUpTo(0) { inclusive = true } } }) }
                composable<PrivacyRoute> { PrivacyScreen(back) }
                composable<NotificationPrefsRoute> { NotificationPrefsScreen(back) }
                composable<BlockedRoute> { BlockedScreen(back) }
                composable<PremiumRoute> { PremiumScreen(back) }
            }
            AnimatedVisibility(showBar, Modifier.align(Alignment.BottomCenter), enter = slideInVertically { it }, exit = slideOutVertically { it }) {
                BottomBar(dest) { nav.toTab(it) }
            }
        }
    }
}

/** The onboarding flow shares one ViewModel scoped to the Welcome→ProfileSetup back stack. */
@Composable
private inline fun <reified VM : androidx.lifecycle.ViewModel> sharedVm(nav: NavHostController): VM {
    val owner = remember(nav.currentBackStackEntry) {
        runCatching { nav.getBackStackEntry<Welcome>() }.getOrNull() ?: runCatching { nav.getBackStackEntry<SignUp>() }.getOrNull() ?: nav.currentBackStackEntry!!
    }
    return hiltViewModel(owner)
}

private fun NavHostController.toTab(route: Any) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
private fun BottomBar(dest: androidx.navigation.NavDestination?, onSelect: (Any) -> Unit) {
    val c = NearbyTheme.colors
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().background(c.surface.copy(alpha = 0.98f)).border(1.dp, c.border.copy(alpha = 0.6f)).navigationBarsPadding().height(68.dp),
            verticalAlignment = Alignment.CenterVertically) {
            tabs.forEach { t ->
                val selected = dest?.hierarchy?.any { it.hasRoute(t.route::class) } == true
                if (t.route == CreateTab) {
                    // Floating, visually prominent Create action
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Box(Modifier.offset(y = (-14).dp).size(60.dp).shadow(14.dp, CircleShape, spotColor = c.accent).clip(CircleShape).background(c.accentGradient)
                            .clickable(role = Role.Button) { onSelect(t.route) }.semantics { contentDescription = tr("Create") }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Add, null, tint = Color.White, modifier = Modifier.size(30.dp))
                        }
                    }
                } else {
                    Column(Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Tab) { onSelect(t.route) }.semantics { contentDescription = tr(t.label) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Icon(if (selected) t.selectedIcon else t.icon, null, tint = if (selected) c.accent else c.textSecondary)
                        Spacer(Modifier.height(2.dp))
                        Text(t.label, style = NearbyTheme.type.labelSmall, color = if (selected) c.accent else c.textSecondary)
                    }
                }
            }
        }
    }
}
