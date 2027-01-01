package app.nearby.feature.onboarding

import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import com.baniantree.lang.tr
import android.Manifest
import android.app.DatePickerDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.nearby.core.designsystem.component.*
import app.nearby.core.designsystem.theme.NearbyIcons
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.Categories
import app.nearby.core.model.Cities
import app.nearby.ui.NearbyScaffold
import app.nearby.ui.imageOnly
import app.nearby.ui.rememberImagePicker
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
fun BrandMark(size: androidx.compose.ui.unit.Dp = 72.dp) {
    val c = NearbyTheme.colors
    Box(Modifier.size(size).clip(RoundedCornerRadius(size * 0.3f)).background(c.accentGradient), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Place, null, tint = Color.White, modifier = Modifier.size(size * 0.55f))
    }
}

private fun RoundedCornerRadius(d: androidx.compose.ui.unit.Dp) = androidx.compose.foundation.shape.RoundedCornerShape(d)  // brand squircle

/** Ambient glow behind onboarding screens. */
private fun Modifier.glow(c1: Color, c2: Color) = drawBehind {
    drawCircle(Brush.radialGradient(listOf(c1.copy(alpha = 0.35f), Color.Transparent), center = Offset(size.width * 0.85f, size.height * 0.1f), radius = size.width * 0.8f))
    drawCircle(Brush.radialGradient(listOf(c2.copy(alpha = 0.22f), Color.Transparent), center = Offset(size.width * 0.1f, size.height * 0.55f), radius = size.width * 0.7f))
}

@Composable
fun WelcomeScreen(onGetStarted: () -> Unit, onLogin: () -> Unit) {
    val c = NearbyTheme.colors
    val pulse = rememberInfiniteTransition(label = "pulse")
    val scale by pulse.animateFloat(1f, 1.06f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "s")
    Column(Modifier.fillMaxSize().background(c.background).glow(c.accent, c.accentSecondary).systemBarsPadding().padding(Spacing.lg)) {
        Spacer(Modifier.weight(1f))
        Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) { BrandMark(88.dp) }
        Spacer(Modifier.height(Spacing.lg))
        Text("Nearby", style = NearbyTheme.type.display, color = c.text)
        Spacer(Modifier.height(Spacing.sm))
        Text("Your city. Your people.\nYour moments.", style = NearbyTheme.type.headline, color = c.textSecondary)
        Spacer(Modifier.weight(1.2f))
        NearbyButton("Get started", onGetStarted, Modifier.fillMaxWidth())
        Spacer(Modifier.height(Spacing.sm))
        NearbyButton("I already have an account", onLogin, Modifier.fillMaxWidth(), ButtonVariant.Ghost)
        Spacer(Modifier.height(Spacing.sm))
        Text("For adults 18+. By continuing you agree to the Terms and Privacy Policy.", style = NearbyTheme.type.labelSmall, color = c.textTertiary,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}


private data class IntroPage(val icon: ImageVector, val title: String, val body: String)

@Composable
fun IntroScreen(onDone: () -> Unit) {
    val pages = listOf(
        IntroPage(Icons.Outlined.Explore, "Discover what's on around you", "Concerts, meetups, workshops and festivals — from organizers near you and licensed ticket partners."),
        IntroPage(Icons.Outlined.SportsTennis, "Find people for anything", "Need two badminton partners or a Sunday cricket team? Post an activity and fill the spots."),
        IntroPage(Icons.Outlined.Groups, "Belong to local communities", "Runners, photographers, founders, cyclists — join groups that meet in your city."),
    )
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val c = NearbyTheme.colors
    Column(Modifier.fillMaxSize().background(c.background).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(Spacing.md), horizontalArrangement = Arrangement.End) { TextButton(onClick = onDone) { Text("Skip", color = c.textSecondary) } }
        HorizontalPager(pager, Modifier.weight(1f)) { i ->
            val p = pages[i]
            Column(Modifier.fillMaxSize().padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.Center) {
                Box(Modifier.size(140.dp).clip(CircleShape).background(Brush.linearGradient(NearbyIcons.coverColors(listOf("festivals", "badminton", "outdoors")[i]))),
                    contentAlignment = Alignment.Center) { Icon(p.icon, null, tint = Color.White, modifier = Modifier.size(64.dp)) }
                Spacer(Modifier.height(Spacing.xl))
                Text(p.title, style = NearbyTheme.type.headline, color = c.text)
                Spacer(Modifier.height(Spacing.sm))
                Text(p.body, style = NearbyTheme.type.body, color = c.textSecondary)
            }
        }
        Row(Modifier.fillMaxWidth().padding(Spacing.lg), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(pages.size) { i ->
                    val w by animateDpAsState(if (pager.currentPage == i) 24.dp else 8.dp, label = "dot")
                    Box(Modifier.height(8.dp).width(w).clip(Radius.chip).background(if (pager.currentPage == i) c.accent else c.border))
                }
            }
            NearbyButton(if (pager.currentPage == pages.lastIndex) "Continue" else "Next",
                { if (pager.currentPage == pages.lastIndex) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } })
        }
    }
}

@Composable
fun LocationPermissionScreen(vm: OnboardingViewModel, onContinue: () -> Unit, onManual: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) vm.useDeviceLocation(onContinue) else onManual()
    }
    Column(Modifier.fillMaxSize().background(c.background).systemBarsPadding().padding(Spacing.lg)) {
        Spacer(Modifier.weight(0.6f))
        Box(Modifier.size(96.dp).clip(CircleShape).background(c.accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.MyLocation, null, tint = c.accent, modifier = Modifier.size(44.dp))
        }
        Spacer(Modifier.height(Spacing.lg))
        Text("See what's happening near you", style = NearbyTheme.type.headline)
        Spacer(Modifier.height(Spacing.sm))
        Text("Nearby uses your approximate location while you use the app to show events and activities around you.", style = NearbyTheme.type.body, color = c.textSecondary)
        Spacer(Modifier.height(Spacing.md))
        listOf(
            Icons.Outlined.VisibilityOff to "Other people never see your location or movements.",
            Icons.Outlined.NearMe to "We round it to about 1 km before using it.",
            Icons.Outlined.Block to "No background tracking — only while the app is open.",
        ).forEach { (icon, text) ->
            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = c.success, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(12.dp))
                Text(text, style = NearbyTheme.type.bodySmall, color = c.text)
            }
        }
        if (ui.locationError != null) { Spacer(Modifier.height(Spacing.md)); InlineBanner(ui.locationError!!, Icons.Outlined.LocationOff) }
        Spacer(Modifier.weight(1f))
        NearbyButton("Use my location", {
            launcher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }, Modifier.fillMaxWidth(), icon = Icons.Outlined.MyLocation, loading = ui.locating)
        Spacer(Modifier.height(Spacing.sm))
        NearbyButton("Choose city manually", onManual, Modifier.fillMaxWidth(), ButtonVariant.Secondary)
    }
}

@Composable
fun ManualCityScreen(vm: OnboardingViewModel, onBack: () -> Unit, onPicked: () -> Unit) {
    var q by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf<String?>(null) }
    val c = NearbyTheme.colors
    NearbyScaffold("Choose your city", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            SearchField(q, { q = it }, "Search city or area", Modifier.padding(horizontal = Spacing.gutter))
            Spacer(Modifier.height(Spacing.sm))
            LazyColumn {
                items(Cities.search(q), key = { it.name }) { city ->
                    Column {
                        SettingsRow(city.name, subtitle = city.state, icon = Icons.Outlined.LocationCity, onClick = {
                            if (city.areas.isEmpty()) { vm.chooseCity(city, null); onPicked() } else expanded = if (expanded == city.name) null else city.name
                        }, trailing = if (city.areas.isNotEmpty()) ({ Icon(if (expanded == city.name) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = c.textSecondary) }) else null)
                        if (expanded == city.name) {
                            SettingsRow("All of ${city.name}", Modifier.padding(start = 40.dp), onClick = { vm.chooseCity(city, null); onPicked() })
                            city.areas.forEach { a -> SettingsRow(a.first, Modifier.padding(start = 40.dp), onClick = { vm.chooseCity(city, a); onPicked() }) }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InterestsScreen(vm: OnboardingViewModel, onContinue: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    Column(Modifier.fillMaxSize().background(c.background).systemBarsPadding()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Spacing.lg)) {
            Text("What are you into?", style = NearbyTheme.type.headline)
            Spacer(Modifier.height(Spacing.xs))
            Text("Pick a few — we'll use them to recommend events and activities.", style = NearbyTheme.type.body, color = c.textSecondary)
            Spacer(Modifier.height(Spacing.lg))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Categories.interests.forEach { cat -> NearbyChip(cat.label, cat.slug in ui.interests, { vm.toggleInterest(cat.slug) }, icon = NearbyIcons.category(cat.slug)) }
            }
        }
        Column(Modifier.padding(Spacing.lg)) {
            Text(if (ui.interests.size < 3) "Choose at least 3 for better recommendations" else "${ui.interests.size} selected",
                style = NearbyTheme.type.labelSmall, color = c.textSecondary)
            Spacer(Modifier.height(Spacing.sm))
            NearbyButton("Continue", { vm.saveInterests(); onContinue() }, Modifier.fillMaxWidth(), enabled = ui.interests.isNotEmpty())
        }
    }
}

@Composable
fun SignUpScreen(vm: OnboardingViewModel, login: Boolean, onPhone: () -> Unit, onSignedIn: (Boolean) -> Unit, onSwitch: () -> Unit, onBack: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.autoGoogleSignIn(context, returningOnly = !login, onSignedIn) }
    Column(Modifier.fillMaxSize().background(c.background).glow(c.accent, c.accentSecondary).systemBarsPadding().padding(Spacing.lg)) {
        IconButton(onClick = onBack, Modifier.offset(x = (-12).dp)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
        Spacer(Modifier.weight(0.5f))
        BrandMark(56.dp)
        Spacer(Modifier.height(Spacing.lg))
        Text(if (login) "Welcome back" else "Create your account", style = NearbyTheme.type.headline)
        Spacer(Modifier.height(Spacing.xs))
        Text(if (login) "Log in to see what's happening near you." else "Join events, find activity partners and meet your city.",
            style = NearbyTheme.type.body, color = c.textSecondary)
        if (ui.isDemo) { Spacer(Modifier.height(Spacing.md)); InlineBanner("Demo mode: no backend is configured, so sign-in creates a local demo account.", Icons.Outlined.Science) }
        Spacer(Modifier.weight(1f))
        NearbyButton("Continue with Google", { vm.googleSignIn(context, onSignedIn) }, Modifier.fillMaxWidth(), ButtonVariant.Secondary, icon = Icons.Outlined.AccountCircle, loading = ui.busy)
        Spacer(Modifier.height(Spacing.sm))
        NearbyButton("Continue with phone", onPhone, Modifier.fillMaxWidth(), icon = Icons.Outlined.PhoneAndroid)
        if (ui.error != null) { Spacer(Modifier.height(Spacing.sm)); Text(ui.error!!, color = c.danger, style = NearbyTheme.type.bodySmall) }
        Spacer(Modifier.height(Spacing.md))
        TextButton(onClick = onSwitch, Modifier.align(Alignment.CenterHorizontally)) {
            Text(if (login) "New here? Create an account" else "Already have an account? Log in", color = c.accent, style = NearbyTheme.type.label)
        }
    }
}


@Composable
fun PhoneAuthScreen(vm: OnboardingViewModel, onBack: () -> Unit, onSignedIn: (Boolean) -> Unit) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    NearbyScaffold(if (ui.codeSent) "Enter code" else "Your phone number", { if (ui.codeSent) vm.editPhone() else onBack() }) { pad ->
        Column(Modifier.padding(pad).padding(Spacing.lg).fillMaxSize()) {
            AnimatedContent(ui.codeSent, label = "otp") { sent ->
                Column {
                    if (!sent) {
                        Text("We'll text you a 6-digit code to verify it's you.", style = NearbyTheme.type.body, color = c.textSecondary)
                        Spacer(Modifier.height(Spacing.lg))
                        NearbyTextField(ui.phone, vm::setPhone, "Mobile number", placeholder = "98765 43210", leading = Icons.Outlined.Phone,
                            helper = "Indian numbers get +91 automatically", error = ui.error,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { vm.sendCode() }))
                        Spacer(Modifier.height(Spacing.lg))
                        NearbyButton("Send code", vm::sendCode, Modifier.fillMaxWidth(), loading = ui.busy, enabled = ui.phone.length >= 10)
                    } else {
                        Text("Sent to ${ui.phone}", style = NearbyTheme.type.body, color = c.textSecondary)
                        if (ui.isDemo) { Spacer(Modifier.height(Spacing.sm)); InlineBanner("Demo mode: use code ${OnboardingViewModel.DEMO_CODE}", Icons.Outlined.Science) }
                        Spacer(Modifier.height(Spacing.lg))
                        OtpBoxes(ui.code, vm::setCode) { vm.verifyCode(onSignedIn) }
                        if (ui.error != null) { Spacer(Modifier.height(Spacing.sm)); Text(ui.error!!, color = c.danger, style = NearbyTheme.type.bodySmall) }
                        Spacer(Modifier.height(Spacing.lg))
                        NearbyButton("Verify", { vm.verifyCode(onSignedIn) }, Modifier.fillMaxWidth(), loading = ui.busy, enabled = ui.code.length == 6)
                        Spacer(Modifier.height(Spacing.sm))
                        TextButton(onClick = vm::sendCode, enabled = ui.resendIn == 0, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                            Text(if (ui.resendIn > 0) "Resend code in ${ui.resendIn}s" else "Resend code", color = if (ui.resendIn > 0) c.textTertiary else c.accent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OtpBoxes(code: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    val c = NearbyTheme.colors
    androidx.compose.foundation.text.BasicTextField(
        value = code, onValueChange = { onChange(it); if (it.length == 6) onDone() },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        decorationBox = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(6) { i ->
                    val ch = code.getOrNull(i)?.toString() ?: ""
                    Box(Modifier.size(48.dp, 58.dp).clip(Radius.button).background(c.surface)
                        .border(1.5.dp, if (i == code.length) c.accent else c.border, Radius.button), contentAlignment = Alignment.Center) {
                        Text(ch, style = NearbyTheme.type.title)
                    }
                }
            }
        },
        modifier = Modifier.semantics { contentDescription = tr("One-time code") },
    )
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileSetupScreen(vm: OnboardingViewModel, onDone: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val c = NearbyTheme.colors
    val context = LocalContext.current
    val picker = rememberImagePicker(vm::pickAvatar)
    NearbyScaffold("Set up your profile", null) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(Spacing.lg)) {
            Box(Modifier.align(Alignment.CenterHorizontally).clickable { picker.launch(imageOnly()) }) {
                Avatar(ui.avatarPreview?.toString() ?: ui.avatarUrl, ui.fullName.ifBlank { "You" }, 104.dp, ring = true)
                Box(Modifier.align(Alignment.BottomEnd).size(34.dp).clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) {
                    if (ui.uploading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    else Icon(Icons.Outlined.PhotoCamera, "Add profile photo", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
            Spacer(Modifier.height(Spacing.lg))
            NearbyTextField(ui.fullName, vm::setFullName, "Full name", leading = Icons.Outlined.Person)
            Spacer(Modifier.height(Spacing.md))
            NearbyTextField(ui.username, vm::setUsername, "Username", leading = Icons.Outlined.AlternateEmail,
                error = ui.usernameStatus?.takeIf { it != "available" && it != "checking" },
                helper = when (ui.usernameStatus) { "available" -> "✓ Available"; "checking" -> "Checking…"; else -> "Letters, numbers, _ and ." })
            Spacer(Modifier.height(Spacing.md))
            val dobText = ui.dob?.let { "%02d/%02d/%d".format(it.dayOfMonth, it.monthValue, it.year) } ?: ""
            Box(Modifier.clickable {
                val d = ui.dob ?: LocalDate.now().minusYears(25)
                DatePickerDialog(context, { _, y, m, day -> vm.setDob(LocalDate.of(y, m + 1, day)) }, d.year, d.monthValue - 1, d.dayOfMonth)
                    .apply { datePicker.maxDate = System.currentTimeMillis() }.show()
            }) {
                NearbyTextField(dobText, {}, "Date of birth", leading = Icons.Outlined.Cake, enabled = false,
                    helper = "Private — never shown on your profile. You must be 18+.",
                    error = ui.dob?.let { if (!app.nearby.core.model.Validation.isAdult(it)) "Nearby is for people 18 and over" else null })
            }
            Spacer(Modifier.height(Spacing.md))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                NearbyTextField(ui.city, vm::setCity, "City", Modifier.weight(1f), leading = Icons.Outlined.LocationCity)
                NearbyTextField(ui.area, vm::setArea, "Area (optional)", Modifier.weight(1f))
            }
            Spacer(Modifier.height(Spacing.md))
            NearbyTextField(ui.bio, vm::setBio, "Short bio", singleLine = false, minLines = 3, maxLength = 280, placeholder = "What do you love doing?")
            Spacer(Modifier.height(Spacing.md))
            Text("Interests", style = NearbyTheme.type.label)
            Spacer(Modifier.height(Spacing.sm))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Categories.interests.forEach { cat -> NearbyChip(cat.label, cat.slug in ui.interests, { vm.toggleInterest(cat.slug) }) }
            }
            if (ui.error != null) { Spacer(Modifier.height(Spacing.md)); Text(ui.error!!, color = c.danger, style = NearbyTheme.type.bodySmall) }
            Spacer(Modifier.height(Spacing.lg))
            NearbyButton("Finish", { vm.completeProfile(onDone) }, Modifier.fillMaxWidth(), loading = ui.busy, enabled = vm.profileValid)
            Spacer(Modifier.height(Spacing.lg))
        }
    }
}
