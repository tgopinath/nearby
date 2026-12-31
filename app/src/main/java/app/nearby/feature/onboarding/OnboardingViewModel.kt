package app.nearby.feature.onboarding

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.nearby.BuildConfig
import app.nearby.core.data.demo.DemoRemote
import app.nearby.core.data.local.SettingsStore
import app.nearby.core.data.remote.NearbyException
import app.nearby.core.data.remote.ProfileDraft
import app.nearby.core.data.repository.AuthRepository
import app.nearby.core.data.repository.AuthState
import app.nearby.core.data.repository.LocationRepository
import app.nearby.core.data.repository.SocialRepository
import app.nearby.core.model.*
import app.nearby.platform.Analytics
import app.nearby.platform.ImageCompressor
import app.nearby.platform.LocationProvider
import app.nearby.platform.LocationResult
import app.nearby.ui.userMessage
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject

data class OnboardingUi(
    val interests: Set<String> = emptySet(),
    val location: BrowseLocation? = null,
    val locating: Boolean = false,
    val locationError: String? = null,
    // auth
    val phone: String = "",
    val codeSent: Boolean = false,
    val code: String = "",
    val resendIn: Int = 0,
    val busy: Boolean = false,
    val error: String? = null,
    // profile
    val fullName: String = "",
    val username: String = "",
    val usernameStatus: String? = null,          // null, "checking", "available", or an error message
    val dob: LocalDate? = null,
    val city: String = "",
    val area: String = "",
    val bio: String = "",
    val avatarUrl: String? = null,
    val avatarPreview: Uri? = null,
    val uploading: Boolean = false,
    val isDemo: Boolean = false,
)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val auth: AuthRepository,
    private val settings: SettingsStore,
    private val locations: LocationRepository,
    private val locationProvider: LocationProvider,
    private val social: SocialRepository,
    private val analytics: Analytics,
) : ViewModel() {
    private val _ui = MutableStateFlow(OnboardingUi(isDemo = auth.isDemo))
    val ui: StateFlow<OnboardingUi> = _ui
    val authState = auth.state
    private var usernameJob: Job? = null
    private var resendJob: Job? = null

    init {
        viewModelScope.launch {
            val s = settings.current()
            _ui.update { it.copy(interests = s.interests.toSet(), location = s.location, city = s.location?.label?.substringAfterLast(", ")?.trim() ?: "") }
        }
    }

    fun toggleInterest(slug: String) = _ui.update { u ->
        val next = if (slug in u.interests) u.interests - slug else u.interests + slug
        if (slug !in u.interests) analytics.track("interest_selected", mapOf("category" to slug))
        u.copy(interests = next)
    }
    fun saveInterests() = viewModelScope.launch { settings.setInterests(_ui.value.interests.toList()) }

    fun useDeviceLocation(onDone: () -> Unit) = viewModelScope.launch {
        _ui.update { it.copy(locating = true, locationError = null) }
        settings.setLocationAsked()
        when (val r = locationProvider.current()) {
            is LocationResult.Found -> {
                locations.set(r.location); analytics.track("location_permission_granted")
                _ui.update { it.copy(locating = false, location = r.location, city = r.location.label.substringAfterLast(", ").trim()) }
                onDone()
            }
            LocationResult.NoPermission -> _ui.update { it.copy(locating = false, locationError = "Location permission wasn't granted. You can pick your city instead.") }
            LocationResult.Unavailable -> _ui.update { it.copy(locating = false, locationError = "We couldn't get your location. Check that location is on, or pick your city.") }
        }
    }

    fun chooseCity(city: Cities.City, area: Pair<String, GeoPoint>?) = viewModelScope.launch {
        val loc = BrowseLocation(if (area != null) "${area.first}, ${city.name}" else city.name, area?.second ?: city.point, isFromDevice = false)
        locations.set(loc); settings.setLocationAsked()
        _ui.update { it.copy(location = loc, city = city.name, area = area?.first ?: it.area) }
    }

    // ---------------------------------------------------------------- phone OTP
    fun setPhone(p: String) = _ui.update { it.copy(phone = p.filter { c -> c.isDigit() || c == '+' || c == ' ' }.take(16), error = null) }
    fun setCode(c: String) = _ui.update { it.copy(code = c.filter(Char::isDigit).take(6), error = null) }

    fun sendCode() = viewModelScope.launch {
        val phone = Validation.normalizePhone(_ui.value.phone) ?: run { _ui.update { it.copy(error = "Enter a valid mobile number") }; return@launch }
        _ui.update { it.copy(busy = true, error = null) }
        runCatching { auth.sendOtp(phone) }
            .onSuccess { _ui.update { it.copy(busy = false, codeSent = true, code = "") }; startResendTimer() }
            .onFailure { e -> _ui.update { it.copy(busy = false, error = e.userMessage()) } }
    }

    private fun startResendTimer() {
        resendJob?.cancel()
        resendJob = viewModelScope.launch { for (s in 60 downTo 0) { _ui.update { it.copy(resendIn = s) }; delay(1000) } }
    }

    fun verifyCode(onSignedIn: (needsProfile: Boolean) -> Unit) = viewModelScope.launch {
        val phone = Validation.normalizePhone(_ui.value.phone) ?: return@launch
        if (_ui.value.code.length != 6) { _ui.update { it.copy(error = "Enter the 6-digit code") }; return@launch }
        _ui.update { it.copy(busy = true, error = null) }
        runCatching { auth.verifyOtp(phone, _ui.value.code) }
            .onSuccess { s -> _ui.update { it.copy(busy = false) }; analytics.track("registration_completed", mapOf("method" to "phone")); onSignedIn(s is AuthState.NeedsProfile) }
            .onFailure { e -> _ui.update { it.copy(busy = false, error = e.userMessage()) } }
    }

    fun editPhone() = _ui.update { it.copy(codeSent = false, code = "", error = null) }

    // ---------------------------------------------------------------- Google (Credential Manager → Supabase id_token grant)
    fun googleSignIn(activityContext: Context, onSignedIn: (needsProfile: Boolean) -> Unit) = viewModelScope.launch {
        _ui.update { it.copy(busy = true, error = null) }
        runCatching {
            if (auth.isDemo) return@runCatching auth.signInWithGoogle("demo", null)
            if (BuildConfig.GOOGLE_WEB_CLIENT_ID.isBlank()) throw NearbyException("google_not_configured", "Google sign-in isn't configured for this build. Use your phone number instead.")
            val rawNonce = UUID.randomUUID().toString()
            val hashed = MessageDigest.getInstance("SHA-256").digest(rawNonce.toByteArray()).joinToString("") { "%02x".format(it) }
            val option = GetGoogleIdOption.Builder().setServerClientId(BuildConfig.GOOGLE_WEB_CLIENT_ID).setFilterByAuthorizedAccounts(false)
                .setNonce(hashed).setAutoSelectEnabled(false).build()
            val result = CredentialManager.create(activityContext).getCredential(activityContext, GetCredentialRequest.Builder().addCredentialOption(option).build())
            val token = GoogleIdTokenCredential.createFrom(result.credential.data).idToken
            auth.signInWithGoogle(token, rawNonce)
        }.onSuccess { s ->
            _ui.update { it.copy(busy = false) }; analytics.track("registration_completed", mapOf("method" to "google")); onSignedIn(s is AuthState.NeedsProfile)
        }.onFailure { e ->
            _ui.update { it.copy(busy = false, error = if (e is GetCredentialCancellationException) null else e.userMessage()) }
        }
    }

    /** Google sign-in by itself when the screen opens: no tap for someone who used it here before. */
    fun autoGoogleSignIn(activityContext: Context, returningOnly: Boolean, onSignedIn: (needsProfile: Boolean) -> Unit) = viewModelScope.launch {
        if (auth.isDemo || _ui.value.busy) return@launch
        val rawNonce = UUID.randomUUID().toString()
        val hashed = MessageDigest.getInstance("SHA-256").digest(rawNonce.toByteArray()).joinToString("") { "%02x".format(it) }
        val token = com.baniantree.signin.autoGoogleIdToken(activityContext, BuildConfig.GOOGLE_WEB_CLIENT_ID, hashed, returningOnly) ?: return@launch
        if (_ui.value.busy) return@launch
        _ui.update { it.copy(busy = true, error = null) }
        runCatching { auth.signInWithGoogle(token, rawNonce) }
            .onSuccess { s -> _ui.update { it.copy(busy = false) }; onSignedIn(s is AuthState.NeedsProfile) }
            .onFailure { e -> _ui.update { it.copy(busy = false, error = e.userMessage()) } }
    }

    // ---------------------------------------------------------------- profile
    fun setFullName(v: String) = _ui.update { it.copy(fullName = v.take(80)) }
    fun setBio(v: String) = _ui.update { it.copy(bio = v.take(280)) }
    fun setCity(v: String) = _ui.update { it.copy(city = v.take(60)) }
    fun setArea(v: String) = _ui.update { it.copy(area = v.take(60)) }
    fun setDob(d: LocalDate) = _ui.update { it.copy(dob = d) }

    fun setUsername(v: String) {
        val clean = v.trim().take(24)
        _ui.update { it.copy(username = clean, usernameStatus = Validation.usernameError(clean)) }
        usernameJob?.cancel()
        if (Validation.usernameError(clean) != null) return
        usernameJob = viewModelScope.launch {
            _ui.update { it.copy(usernameStatus = "checking") }
            delay(400)
            val ok = runCatching { auth.usernameAvailable(clean) }.getOrDefault(true)
            _ui.update { it.copy(usernameStatus = if (ok) "available" else "That username is taken") }
        }
    }

    fun pickAvatar(uri: Uri) = viewModelScope.launch {
        _ui.update { it.copy(avatarPreview = uri, uploading = true) }
        val bytes = ImageCompressor.compress(context, uri, maxSide = 800) ?: run { _ui.update { it.copy(uploading = false, error = "Couldn't read that image") }; return@launch }
        runCatching { social.upload("avatars", "avatar-${UUID.randomUUID()}.jpg", bytes) }
            .onSuccess { url -> _ui.update { it.copy(avatarUrl = url, uploading = false) } }
            .onFailure { e -> _ui.update { it.copy(uploading = false, error = e.userMessage()) } }
    }

    val profileValid get() = _ui.value.let { u ->
        u.fullName.isNotBlank() && u.usernameStatus == "available" && u.dob != null && Validation.isAdult(u.dob) && u.city.isNotBlank() && !u.uploading
    }

    fun completeProfile(onDone: () -> Unit) = viewModelScope.launch {
        val u = _ui.value
        if (u.dob == null || !Validation.isAdult(u.dob)) { _ui.update { it.copy(error = "Nearby is for people 18 and over.") }; return@launch }
        _ui.update { it.copy(busy = true, error = null) }
        runCatching {
            auth.completeProfile(ProfileDraft(u.username, u.fullName.trim(), u.dob, u.city.trim(), u.area.ifBlank { null }, u.bio.ifBlank { null }, u.interests.toList(), u.avatarUrl))
        }.onSuccess {
            settings.setOnboardingDone(true); analytics.setUser(it.id); analytics.track("onboarding_completed", mapOf("count" to u.interests.size))
            _ui.update { s -> s.copy(busy = false) }; onDone()
        }.onFailure { e -> _ui.update { it.copy(busy = false, error = e.userMessage()) } }
    }

    fun finishWithExistingProfile() = viewModelScope.launch { settings.setOnboardingDone(true) }
    companion object { const val DEMO_CODE = DemoRemote.DEMO_OTP }
}
