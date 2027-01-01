package app.nearby.core.designsystem.component

import com.baniantree.lang.Text
import com.baniantree.lang.Icon
import com.baniantree.lang.tr
import androidx.compose.animation.core.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nearby.core.designsystem.theme.NearbyIcons
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import coil3.compose.SubcomposeAsyncImage

// ================================================================== buttons
enum class ButtonVariant { Primary, Secondary, Ghost, Danger, Success }

@Composable
fun NearbyButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: ButtonVariant = ButtonVariant.Primary,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    compact: Boolean = false,
) {
    val c = NearbyTheme.colors
    val (bg, fg, border) = when (variant) {
        ButtonVariant.Primary -> Triple(c.accent, c.onAccent, null)
        ButtonVariant.Secondary -> Triple(c.surfaceRaised, c.text, BorderStroke(1.dp, c.border))
        ButtonVariant.Ghost -> Triple(Color.Transparent, c.text, null)
        ButtonVariant.Danger -> Triple(c.danger.copy(alpha = 0.14f), c.danger, null)
        ButtonVariant.Success -> Triple(c.success.copy(alpha = 0.16f), c.success, null)
    }
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.heightIn(min = if (compact) 40.dp else 52.dp),
        shape = Radius.button,
        border = border,
        contentPadding = PaddingValues(horizontal = if (compact) 14.dp else 20.dp, vertical = 0.dp),
        colors = ButtonDefaults.buttonColors(containerColor = bg, contentColor = fg,
            disabledContainerColor = c.surfaceRaised, disabledContentColor = c.textTertiary),
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = fg)
        } else {
            if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(Spacing.sm)) }
            Text(text, style = NearbyTheme.type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun IconCircleButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                     tint: Color = NearbyTheme.colors.text, background: Color = NearbyTheme.colors.surfaceRaised, size: Dp = 44.dp, badge: Int = 0) {
    Box(modifier) {
        Box(
            Modifier.size(size).clip(CircleShape).background(background)
                .clickable(role = Role.Button, onClickLabel = tr(contentDescription), onClick = onClick)
                .semantics { this.contentDescription = tr(contentDescription) },
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.48f)) }
        if (badge > 0) Box(
            Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = (-2).dp).defaultMinSize(18.dp, 18.dp).clip(CircleShape)
                .background(NearbyTheme.colors.accentSecondary).padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) { Text(if (badge > 99) "99+" else "$badge", style = NearbyTheme.type.overline, color = Color.White) }
    }
}

// ================================================================== inputs
@Composable
fun NearbyTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    error: String? = null,
    helper: String? = null,
    leading: ImageVector? = null,
    trailing: @Composable (() -> Unit)? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLength: Int? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    enabled: Boolean = true,
) {
    val c = NearbyTheme.colors
    Column(modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = { if (maxLength == null || it.length <= maxLength) onValueChange(it) },
            label = { Text(label) },
            placeholder = placeholder?.let { { Text(it, color = c.textTertiary) } },
            leadingIcon = leading?.let { { Icon(it, null, tint = c.textSecondary) } },
            trailingIcon = trailing,
            isError = error != null,
            singleLine = singleLine,
            minLines = minLines,
            enabled = enabled,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            visualTransformation = visualTransformation,
            shape = Radius.input,
            textStyle = NearbyTheme.type.body,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = c.accent, unfocusedBorderColor = c.border, errorBorderColor = c.danger,
                focusedContainerColor = c.surface, unfocusedContainerColor = c.surface, disabledContainerColor = c.surface,
                focusedLabelColor = c.accent, unfocusedLabelColor = c.textSecondary, cursorColor = c.accent,
                // disabled fields are used as tap targets for pickers, so they keep the normal look
                disabledTextColor = c.text, disabledBorderColor = c.border, disabledLabelColor = c.textSecondary,
                disabledLeadingIconColor = c.textSecondary, disabledTrailingIconColor = c.textSecondary, disabledPlaceholderColor = c.textTertiary,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        val sub = error ?: helper ?: maxLength?.let { if (!singleLine) "${value.length}/$it" else null }
        if (sub != null) Text(sub, style = NearbyTheme.type.labelSmall, color = if (error != null) c.danger else c.textTertiary,
            modifier = Modifier.padding(start = Spacing.md, top = Spacing.xs))
    }
}

@Composable
fun SearchField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier,
                onSearch: () -> Unit = {}, autoFocus: Boolean = false, onClick: (() -> Unit)? = null) {
    val c = NearbyTheme.colors
    if (onClick != null) {
        Row(
            modifier.fillMaxWidth().height(52.dp).clip(Radius.button).background(c.surface).border(1.dp, c.border, Radius.button)
                .clickable(onClick = onClick).padding(horizontal = Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Search, null, tint = c.textSecondary)
            Spacer(Modifier.width(12.dp))
            Text(placeholder, style = NearbyTheme.type.body, color = c.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(autoFocus) { if (autoFocus) runCatching { focus.requestFocus() } }
    OutlinedTextField(
        value = value, onValueChange = onValueChange, singleLine = true,
        placeholder = { Text(placeholder, color = c.textTertiary, maxLines = 1) },
        leadingIcon = { Icon(Icons.Outlined.Search, null, tint = c.textSecondary) },
        trailingIcon = if (value.isNotEmpty()) ({ IconButton(onClick = { onValueChange("") }) { Icon(Icons.Outlined.Close, "Clear search") } }) else null,
        keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        shape = Radius.button, textStyle = NearbyTheme.type.body,
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.border,
            focusedContainerColor = c.surface, unfocusedContainerColor = c.surface, cursorColor = c.accent),
        modifier = modifier.fillMaxWidth().focusRequester(focus),
    )
}


// ================================================================== chips & badges
@Composable
fun NearbyChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
               trailingIcon: ImageVector? = null, locked: Boolean = false) {
    val c = NearbyTheme.colors
    val bg by animateColorAsState(if (selected) c.accent else c.surface, label = "chipBg")
    val fg by animateColorAsState(if (selected) c.onAccent else c.text, label = "chipFg")
    Row(
        modifier.height(38.dp).clip(Radius.chip).background(bg)
            .then(if (selected) Modifier else Modifier.border(1.dp, c.border, Radius.chip))
            .clickable(role = Role.Checkbox, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(16.dp), tint = fg); Spacer(Modifier.width(6.dp)) }
        Text(text, style = NearbyTheme.type.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = fg, maxLines = 1)
        if (locked) { Spacer(Modifier.width(4.dp)); Icon(Icons.Outlined.WorkspacePremium, "Premium", Modifier.size(14.dp), tint = c.accentSecondary) }
        if (trailingIcon != null) { Spacer(Modifier.width(4.dp)); Icon(trailingIcon, null, Modifier.size(16.dp), tint = fg) }
    }
}

enum class BadgeTone { Neutral, Accent, Coral, Success, Warning, Danger, OnImage }

@Composable
fun NearbyBadge(text: String, tone: BadgeTone = BadgeTone.Neutral, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val c = NearbyTheme.colors
    val (bg, fg) = when (tone) {
        BadgeTone.Neutral -> c.surfaceRaised to c.textSecondary
        BadgeTone.Accent -> c.accent.copy(alpha = 0.18f) to c.accent
        BadgeTone.Coral -> c.accentSecondary.copy(alpha = 0.18f) to c.accentSecondary
        BadgeTone.Success -> c.success.copy(alpha = 0.18f) to c.success
        BadgeTone.Warning -> c.warning.copy(alpha = 0.18f) to c.warning
        BadgeTone.Danger -> c.danger.copy(alpha = 0.16f) to c.danger
        BadgeTone.OnImage -> Color.Black.copy(alpha = 0.55f) to Color.White
    }
    Row(modifier.clip(Radius.badge).background(bg).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, null, Modifier.size(12.dp), tint = fg); Spacer(Modifier.width(4.dp)) }
        Text(text, style = NearbyTheme.type.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = fg, maxLines = 1)
    }
}

/** Required on every piece of demo content so it is never mistaken for a live listing. */
@Composable
fun SampleBadge(modifier: Modifier = Modifier) {
    // Dark scrim + amber text stays legible on any cover colour.
    Row(modifier.clip(Radius.badge).background(Color(0xE6101114)).border(1.dp, NearbyTheme.colors.warning.copy(alpha = 0.6f), Radius.badge)
        .padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Science, null, Modifier.size(12.dp), tint = NearbyTheme.colors.warning)
        Spacer(Modifier.width(4.dp))
        Text("Sample", style = NearbyTheme.type.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = NearbyTheme.colors.warning)
    }
}

// ================================================================== avatars & images
@Composable
fun Avatar(url: String?, name: String, size: Dp = 40.dp, modifier: Modifier = Modifier, ring: Boolean = false) {
    val c = NearbyTheme.colors
    val initials = name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }.ifEmpty { "?" }
    val base = modifier.size(size).clip(CircleShape)
        .then(if (ring) Modifier.border(2.dp, c.accentGradient, CircleShape) else Modifier)
    if (url.isNullOrBlank()) {
        Box(base.background(Brush.linearGradient(NearbyIcons.coverColors(name.lowercase().take(3)))), contentAlignment = Alignment.Center) {
            Text(initials, style = if (size >= 64.dp) NearbyTheme.type.title else NearbyTheme.type.labelSmall, color = Color.White)
        }
    } else {
        SubcomposeAsyncImage(model = url, contentDescription = tr("$name's photo"), contentScale = ContentScale.Crop, modifier = base.background(c.surfaceRaised),
            error = { Box(Modifier.fillMaxSize().background(c.surfaceRaised), contentAlignment = Alignment.Center) { Text(initials, color = c.text) } })
    }
}

@Composable
fun AvatarStack(people: List<Pair<String?, String>>, total: Int, modifier: Modifier = Modifier, size: Dp = 24.dp) {
    val c = NearbyTheme.colors
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(if (people.isEmpty()) 0.dp else size + (size * 0.6f) * (people.take(3).size - 1))) {
            people.take(3).forEachIndexed { i, (url, name) ->
                Avatar(url, name, size, Modifier.offset(x = size * 0.6f * i).border(1.5.dp, c.surface, CircleShape))
            }
        }
        if (total > 0) { Spacer(Modifier.width(6.dp)); Text("$total going", style = NearbyTheme.type.labelSmall, color = c.textSecondary) }
    }
}

/** Cover image with a category gradient fallback (no stock imagery required). */
@Composable
fun CoverImage(url: String?, category: String?, contentDescription: String?, modifier: Modifier = Modifier, iconSize: Dp = 44.dp) {
    val fallback: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(NearbyIcons.coverColors(category), start = Offset.Zero, end = Offset.Infinite)),
            contentAlignment = Alignment.Center) {
            Icon(NearbyIcons.category(category), null, tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(iconSize))
        }
    }
    Box(modifier) {
        if (url.isNullOrBlank()) fallback()
        else SubcomposeAsyncImage(model = url, contentDescription = tr(contentDescription), contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(), loading = { Shimmer(Modifier.fillMaxSize()) }, error = { fallback() })
    }
}

// ================================================================== section header
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, subtitle: String? = null, onSeeAll: (() -> Unit)? = null) {
    val c = NearbyTheme.colors
    Row(modifier.fillMaxWidth().padding(horizontal = Spacing.gutter), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = NearbyTheme.type.title, color = c.text)
            if (subtitle != null) Text(subtitle, style = NearbyTheme.type.bodySmall, color = c.textSecondary)
        }
        if (onSeeAll != null) TextButton(onClick = onSeeAll) {
            Text("See all", style = NearbyTheme.type.label, color = c.accent)
        }
    }
}

// ================================================================== loading / empty / error
@Composable
fun Shimmer(modifier: Modifier = Modifier) {
    val c = NearbyTheme.colors
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-400f, 1200f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "x")
    Box(modifier.background(Brush.linearGradient(listOf(c.surface, c.surfaceRaised, c.surface), start = Offset(x, 0f), end = Offset(x + 400f, 200f))))
}

@Composable
fun SkeletonCard(modifier: Modifier = Modifier, width: Dp = 280.dp) {
    Column(modifier.width(width)) {
        Shimmer(Modifier.fillMaxWidth().height(170.dp).clip(Radius.card))
        Spacer(Modifier.height(10.dp))
        Shimmer(Modifier.fillMaxWidth(0.8f).height(16.dp).clip(Radius.badge))
        Spacer(Modifier.height(8.dp))
        Shimmer(Modifier.fillMaxWidth(0.5f).height(12.dp).clip(Radius.badge))
    }
}

@Composable
fun SkeletonRow(modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = Spacing.gutter, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Shimmer(Modifier.size(84.dp).clip(Radius.cardSmall))
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Shimmer(Modifier.fillMaxWidth(0.9f).height(14.dp).clip(Radius.badge)); Spacer(Modifier.height(8.dp))
            Shimmer(Modifier.fillMaxWidth(0.6f).height(12.dp).clip(Radius.badge)); Spacer(Modifier.height(8.dp))
            Shimmer(Modifier.fillMaxWidth(0.4f).height(12.dp).clip(Radius.badge))
        }
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, message: String, modifier: Modifier = Modifier, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    val c = NearbyTheme.colors
    Column(modifier.fillMaxWidth().padding(Spacing.xl), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(c.accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = c.accent, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(Spacing.md))
        Text(title, style = NearbyTheme.type.titleSmall, color = c.text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Spacing.xs))
        Text(message, style = NearbyTheme.type.bodySmall, color = c.textSecondary, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(Spacing.md))
            NearbyButton(actionLabel, onAction, variant = ButtonVariant.Secondary, compact = true)
        }
    }
}

@Composable
fun ErrorState(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier, offline: Boolean = false) =
    EmptyState(if (offline) Icons.Outlined.WifiOff else Icons.Outlined.ErrorOutline,
        if (offline) "You're offline" else "Something went wrong",
        if (offline) "Showing what we saved earlier. Reconnect to refresh." else message,
        modifier, "Try again", onRetry)

@Composable
fun InlineBanner(text: String, icon: ImageVector, modifier: Modifier = Modifier, tone: BadgeTone = BadgeTone.Warning, action: String? = null, onAction: (() -> Unit)? = null) {
    val c = NearbyTheme.colors
    val color = when (tone) { BadgeTone.Warning -> c.warning; BadgeTone.Danger -> c.danger; BadgeTone.Success -> c.success; else -> c.accent }
    Row(modifier.fillMaxWidth().clip(Radius.button).background(color.copy(alpha = 0.12f)).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = NearbyTheme.type.bodySmall, color = c.text, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text(action, style = NearbyTheme.type.labelSmall, color = color)
        }
    }
}

// ================================================================== dialogs & sheets
@Composable
fun ConfirmDialog(title: String, message: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, destructive: Boolean = false) {
    val c = NearbyTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.surface, shape = Radius.cardLarge,
        title = { Text(title, style = NearbyTheme.type.titleSmall) },
        text = { Text(message, style = NearbyTheme.type.body, color = c.textSecondary) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = if (destructive) c.danger else c.accent, style = NearbyTheme.type.label) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.textSecondary, style = NearbyTheme.type.label) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NearbyBottomSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = NearbyTheme.colors
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface, shape = Radius.sheet,
        dragHandle = { Box(Modifier.padding(vertical = 10.dp).size(36.dp, 4.dp).clip(Radius.chip).background(c.border)) },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = Spacing.md), content = content)
    }
}

@Composable
fun SheetAction(icon: ImageVector, label: String, onClick: () -> Unit, destructive: Boolean = false, subtitle: String? = null) {
    val c = NearbyTheme.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Spacing.lg, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (destructive) c.danger else c.text)
        Spacer(Modifier.width(Spacing.md))
        Column {
            Text(label, style = NearbyTheme.type.body, color = if (destructive) c.danger else c.text)
            if (subtitle != null) Text(subtitle, style = NearbyTheme.type.bodySmall, color = c.textSecondary)
        }
    }
}

@Composable
fun SettingsRow(title: String, modifier: Modifier = Modifier, subtitle: String? = null, icon: ImageVector? = null, trailing: @Composable (() -> Unit)? = null, onClick: (() -> Unit)? = null) {
    val c = NearbyTheme.colors
    Row(modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = Spacing.gutter, vertical = 14.dp).heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, null, tint = c.textSecondary); Spacer(Modifier.width(Spacing.md)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = NearbyTheme.type.body, color = c.text)
            if (subtitle != null) Text(subtitle, style = NearbyTheme.type.bodySmall, color = c.textSecondary)
        }
        if (trailing != null) trailing() else if (onClick != null) Icon(Icons.Outlined.ChevronRight, null, tint = c.textTertiary)
    }
}

@Composable
fun NearbySwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val c = NearbyTheme.colors
    Switch(checked, onCheckedChange, colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = Color.White,
        uncheckedTrackColor = c.surfaceRaised, uncheckedBorderColor = c.border, uncheckedThumbColor = c.textSecondary))
}

@Composable
fun NearbyDivider(modifier: Modifier = Modifier) = HorizontalDivider(modifier, thickness = 1.dp, color = NearbyTheme.colors.border)

@Composable
fun StatBlock(value: String, label: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Column(modifier.clip(Radius.badge).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(Spacing.sm),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = NearbyTheme.type.titleSmall, color = NearbyTheme.colors.text)
        Text(label, style = NearbyTheme.type.labelSmall, color = NearbyTheme.colors.textSecondary)
    }
}
