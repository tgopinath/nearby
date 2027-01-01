package app.nearby

import com.baniantree.lang.KeepLayout
import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.activity.viewModels
import app.nearby.core.data.local.SettingsStore
import app.nearby.core.data.remote.LiveEvent
import app.nearby.core.data.repository.AuthRepository
import app.nearby.core.data.repository.AuthState
import app.nearby.core.data.repository.MessagingRepository
import app.nearby.core.data.repository.NotificationRepository
import app.nearby.core.data.repository.PremiumRepository
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.ThemeMode
import app.nearby.navigation.NearbyNavHost
import app.nearby.platform.Analytics
import app.nearby.platform.DeepLink
import app.nearby.platform.SyncWorker
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    private val auth: AuthRepository,
    settings: SettingsStore,
    private val notifications: NotificationRepository,
    private val messaging: MessagingRepository,
    private val premium: PremiumRepository,
    private val analytics: Analytics,
) : ViewModel() {
    val authState = auth.state
    val settings = settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val ready = combine(auth.state, this.settings) { a, s -> a !is AuthState.Loading && s != null }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val isPremium = auth.state.map { premium.isPremium }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val deepLink = MutableStateFlow<DeepLink?>(null)

    init {
        viewModelScope.launch { auth.restore() }
        // App-wide realtime: new in-app notifications bump the badge; inbox messages land in the cache.
        viewModelScope.launch {
            auth.state.filterIsInstance<AuthState.SignedIn>().distinctUntilChanged { a, b -> a.profile.id == b.profile.id }.collectLatest { s ->
                analytics.setUser(s.profile.id)
                messaging.live(null).catch { }.collect { ev -> if (ev is LiveEvent.NewNotification) notifications.onLive() }
            }
        }
    }
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setKeepOnScreenCondition { !vm.ready.value }
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        handleIntent(intent)
        setContent {
            val ready by vm.ready.collectAsState()
            val settings by vm.settings.collectAsState()
            val auth by vm.authState.collectAsState()
            val premium by vm.isPremium.collectAsState()
            val link by vm.deepLink.collectAsState()
            val mode = when (settings?.theme) { "light" -> ThemeMode.LIGHT; "system" -> ThemeMode.SYSTEM; else -> ThemeMode.DARK }
            NearbyTheme(mode) {
                if (ready) {
                    NotificationPermission(auth is AuthState.SignedIn)
                    KeepLayout { NearbyNavHost(auth, settings?.onboardingDone == true, premium, link) { vm.deepLink.value = null } }
                }
            }
        }
        lifecycleScope.launch { vm.authState.filterIsInstance<AuthState.SignedIn>().first(); SyncWorker.runNow(this@MainActivity) }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }
    private fun handleIntent(intent: Intent?) { DeepLink.parse(intent?.data)?.let { vm.deepLink.value = it } }
}

/** Asks for POST_NOTIFICATIONS once, after sign-in (Android 13+), not during onboarding. */
@Composable
private fun NotificationPermission(signedIn: Boolean) {
    if (Build.VERSION.SDK_INT < 33 || !signedIn) return
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var asked by rememberSaveableBoolean()
    LaunchedEffect(Unit) { if (!asked) { asked = true; launcher.launch(Manifest.permission.POST_NOTIFICATIONS) } }
}

@Composable
private fun rememberSaveableBoolean() = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
