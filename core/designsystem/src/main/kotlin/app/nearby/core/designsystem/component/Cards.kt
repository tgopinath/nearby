package app.nearby.core.designsystem.component

import com.baniantree.lang.asTyped
import com.baniantree.lang.tr
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.outlined.*
import com.baniantree.lang.Icon
import com.baniantree.lang.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.nearby.core.designsystem.theme.NearbyIcons
import app.nearby.core.designsystem.theme.NearbyTheme
import app.nearby.core.designsystem.theme.Radius
import app.nearby.core.designsystem.theme.Spacing
import app.nearby.core.model.*

/** Press-to-scale feedback used by every tappable card. */
@Composable
fun Modifier.pressScale(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.97f else 1f, spring(stiffness = 600f), label = "press")
    return this.graphicsLayer { scaleX = s; scaleY = s }
}

@Composable
private fun SaveButton(saved: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    IconCircleButton(if (saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, if (saved) "Remove from saved" else "Save",
        onToggle, modifier, tint = if (saved) NearbyTheme.colors.accentSecondary else Color.White, background = Color.Black.copy(alpha = 0.45f), size = 36.dp)
}

@Composable
fun PriceLabel(price: Double, currency: String): String = if (price <= 0.0) "Free" else Format.price(price, currency)

/** Large image-first event card for carousels. */
@Composable
fun EventCard(
    event: EventSummary,
    onClick: () -> Unit,
    onToggleSave: () -> Unit,
    onJoin: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 292.dp,
) {
    val c = NearbyTheme.colors
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier.width(width).pressScale(interaction).clip(Radius.card).background(c.surface).border(1.dp, c.border, Radius.card)
            .clickable(interaction, null, onClick = onClick)
            .semantics(mergeDescendants = false) { contentDescription = tr("${event.title}, ${Format.dayTime(event.startTime)}, ${event.venueName}") },
    ) {
        Box(Modifier.fillMaxWidth().height(164.dp)) {
            CoverImage(event.coverImage, event.category, null, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(c.coverScrim))
            Row(Modifier.padding(10.dp).align(Alignment.TopStart), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NearbyBadge(Categories.of(event.category).label, BadgeTone.OnImage, icon = NearbyIcons.category(event.category))
                if (event.isSponsored) NearbyBadge("Sponsored", BadgeTone.OnImage)
                if (event.isSample) SampleBadge()
            }
            SaveButton(event.isSaved, onToggleSave, Modifier.align(Alignment.TopEnd).padding(8.dp))
            Row(Modifier.align(Alignment.BottomStart).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                NearbyBadge(PriceLabel(event.price, event.currency), if (event.isFree) BadgeTone.Success else BadgeTone.OnImage)
                if (event.isExternal) { Spacer(Modifier.width(6.dp)); NearbyBadge("Via ${Format.providerName(event.source)}", BadgeTone.OnImage, icon = Icons.Outlined.OpenInNew) }
            }
        }
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(Format.dayTime(event.startTime).uppercase(), style = NearbyTheme.type.overline, color = c.accentSecondary)
            Spacer(Modifier.height(4.dp))
            Text(asTyped(event.title), style = NearbyTheme.type.titleSmall, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.heightIn(min = 44.dp))
            Spacer(Modifier.height(6.dp))
            MetaLine(if (event.isOnline) Icons.Outlined.Videocam else Icons.Outlined.Place, listOfNotNull(event.venueName, Geo.formatKm(event.distanceKm).ifEmpty { null }).joinToString(" · "))
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val organizer = event.organizerName
                if (organizer != null) {
                    Avatar(event.organizerAvatar, organizer, 24.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(organizer, style = NearbyTheme.type.labelSmall, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (event.organizerVerified) Icon(Icons.Filled.Verified, "Verified organizer", tint = c.accent, modifier = Modifier.size(14.dp))
                } else {
                    Text(attendeeLine(event), style = NearbyTheme.type.labelSmall, color = c.textSecondary, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.width(8.dp))
                JoinPill(event, onJoin)
            }
            if (event.organizerName != null) {
                Spacer(Modifier.height(6.dp))
                Text(attendeeLine(event), style = NearbyTheme.type.labelSmall, color = c.textTertiary)
            }
        }
    }
}

private fun attendeeLine(e: EventSummary): String = buildString {
    append(if (e.goingCount == 1) "1 going" else "${e.goingCount} going")
    if (e.friendsGoing > 0) append(" · ${e.friendsGoing} friend${if (e.friendsGoing > 1) "s" else ""}")
    e.spotsLeft?.let { append(if (it == 0) " · Full" else " · $it spots left") }
}

@Composable
private fun JoinPill(e: EventSummary, onJoin: () -> Unit) {
    val c = NearbyTheme.colors
    val (label, filled) = when {
        e.isExternal -> "Tickets" to true
        e.myRsvp == RsvpStatus.GOING -> "Going" to false
        e.myRsvp == RsvpStatus.WAITLISTED -> "Waitlist" to false
        e.isFull -> "Full" to false
        else -> "Join" to true
    }
    Box(Modifier.height(34.dp).clip(Radius.button).background(if (filled) c.accent else c.success.copy(alpha = 0.16f))
        .clickable(enabled = !(e.isFull && e.myRsvp == null && !e.isExternal), onClick = onJoin).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center) {
        Text(label, style = NearbyTheme.type.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            color = if (filled) c.onAccent else c.success)
    }
}

@Composable
fun MetaLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, modifier: Modifier = Modifier, color: Color = NearbyTheme.colors.textSecondary) {
    if (text.isBlank()) return
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, style = NearbyTheme.type.labelSmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Compact row card for vertical feeds and lists. */
@Composable
fun EventRowCard(event: EventSummary, onClick: () -> Unit, onToggleSave: () -> Unit, modifier: Modifier = Modifier, reason: String? = null) {
    val c = NearbyTheme.colors
    val interaction = remember { MutableInteractionSource() }
    Row(modifier.fillMaxWidth().pressScale(interaction).clip(Radius.cardSmall).background(c.surface).border(1.dp, c.border, Radius.cardSmall)
        .clickable(interaction, null, onClick = onClick).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        CoverImage(event.coverImage, event.category, null, Modifier.size(88.dp).clip(Radius.badge), iconSize = 28.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(Format.dayTime(event.startTime), style = NearbyTheme.type.overline, color = c.accentSecondary)
            Spacer(Modifier.height(2.dp))
            Text(asTyped(event.title), style = NearbyTheme.type.label, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            MetaLine(if (event.isOnline) Icons.Outlined.Videocam else Icons.Outlined.Place, listOfNotNull(event.venueName, Geo.formatKm(event.distanceKm).ifEmpty { null }).joinToString(" · "))
            if (reason != null) { Spacer(Modifier.height(2.dp)); Text(reason, style = NearbyTheme.type.labelSmall, color = c.accent, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                NearbyBadge(PriceLabel(event.price, event.currency), if (event.isFree) BadgeTone.Success else BadgeTone.Neutral)
                if (event.myRsvp == RsvpStatus.GOING) NearbyBadge("Going", BadgeTone.Accent)
                if (event.isExternal) NearbyBadge(Format.providerName(event.source), BadgeTone.Neutral)
                if (event.isSample) SampleBadge()
            }
        }
        IconCircleButton(if (event.isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, if (event.isSaved) "Remove from saved" else "Save",
            onToggleSave, tint = if (event.isSaved) c.accentSecondary else c.textSecondary, background = Color.Transparent, size = 40.dp)
    }
}

@Composable
fun ActivityCard(activity: ActivitySummary, onClick: () -> Unit, onJoin: () -> Unit, modifier: Modifier = Modifier, width: Dp = 272.dp) {
    val c = NearbyTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val fill = activity.participantCount.toFloat() / activity.maxParticipants
    Column(modifier.width(width).pressScale(interaction).clip(Radius.card).background(c.surface).border(1.dp, c.border, Radius.card)
        .clickable(interaction, null, onClick = onClick).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Brush.linearGradient(NearbyIcons.coverColors(activity.category))),
                contentAlignment = Alignment.Center) { Icon(NearbyIcons.category(activity.category), null, tint = Color.White, modifier = Modifier.size(20.dp)) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(Format.dayTime(activity.startTime), style = NearbyTheme.type.overline, color = c.accentSecondary)
                Text(Categories.of(activity.category).label, style = NearbyTheme.type.labelSmall, color = c.textSecondary)
            }
            if (activity.isSample) SampleBadge()
        }
        Spacer(Modifier.height(10.dp))
        Text(asTyped(activity.title), style = NearbyTheme.type.titleSmall, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.heightIn(min = 44.dp))
        Spacer(Modifier.height(6.dp))
        MetaLine(Icons.Outlined.Place, listOfNotNull(activity.meetingPlace, Geo.formatKm(activity.distanceKm).ifEmpty { null }).joinToString(" · "))
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(6.dp).clip(Radius.chip).background(c.surfaceRaised)) {
            Box(Modifier.fillMaxWidth(fill.coerceIn(0.04f, 1f)).fillMaxHeight().clip(Radius.chip).background(if (activity.isFull) c.textTertiary else c.success))
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (activity.isFull) "Full · ${activity.participantCount}/${activity.maxParticipants}"
                else "${activity.remainingSlots} spot${if (activity.remainingSlots == 1) "" else "s"} left · ${activity.participantCount}/${activity.maxParticipants}",
                style = NearbyTheme.type.labelSmall, color = if (activity.isFull) c.textTertiary else c.success, modifier = Modifier.weight(1f))
            val (label, enabled) = when {
                activity.myStatus == ParticipantStatus.APPROVED -> "Joined" to false
                activity.myStatus == ParticipantStatus.PENDING -> "Requested" to false
                activity.isFull -> "Full" to false
                activity.requiresApproval -> "Request" to true
                else -> "Join" to true
            }
            Box(Modifier.height(34.dp).clip(Radius.button).background(if (enabled) c.accent else c.surfaceRaised)
                .clickable(enabled = enabled, onClick = onJoin).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                Text(label, style = NearbyTheme.type.labelSmall, color = if (enabled) c.onAccent else c.textSecondary)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(activity.creatorAvatar, activity.creatorName ?: "Organizer", 22.dp)
            Spacer(Modifier.width(6.dp))
            Text("by ${activity.creatorName ?: "Organizer"}", style = NearbyTheme.type.labelSmall, color = c.textTertiary, maxLines = 1)
            if (!activity.isFree) { Spacer(Modifier.weight(1f)); NearbyBadge(Format.price(activity.price, activity.currency)) }
        }
    }
}

@Composable
fun CommunityCard(community: CommunitySummary, onClick: () -> Unit, onJoin: () -> Unit, modifier: Modifier = Modifier, width: Dp = 236.dp) {
    val c = NearbyTheme.colors
    val interaction = remember { MutableInteractionSource() }
    Column(modifier.width(width).pressScale(interaction).clip(Radius.card).background(c.surface).border(1.dp, c.border, Radius.card)
        .clickable(interaction, null, onClick = onClick)) {
        Box(Modifier.fillMaxWidth().height(96.dp)) {
            CoverImage(community.coverImage, community.category, null, Modifier.fillMaxSize(), iconSize = 30.dp)
            if (community.isSample) SampleBadge(Modifier.align(Alignment.TopEnd).padding(8.dp))
            if (community.visibility == Visibility.PRIVATE) NearbyBadge("Private", BadgeTone.OnImage, Modifier.align(Alignment.TopStart).padding(8.dp), Icons.Outlined.Lock)
        }
        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
            Box(Modifier.offset(y = (-22).dp).size(44.dp).clip(Radius.button).border(3.dp, c.surface, Radius.button)) {
                CoverImage(community.iconImage, community.category, null, Modifier.fillMaxSize(), iconSize = 20.dp)
            }
            Column(Modifier.offset(y = (-14).dp)) {
                Text(asTyped(community.name), style = NearbyTheme.type.titleSmall, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(listOfNotNull("${Format.compact(community.memberCount)} members", community.city, Geo.formatKm(community.distanceKm).ifEmpty { null }).joinToString(" · "),
                    style = NearbyTheme.type.labelSmall, color = c.textSecondary, maxLines = 1)
                Spacer(Modifier.height(10.dp))
                val (label, enabled) = when (community.myStatus) {
                    MembershipStatus.ACTIVE -> "Joined" to false
                    MembershipStatus.PENDING -> "Requested" to false
                    MembershipStatus.INVITED -> "Accept invite" to true
                    else -> (if (community.visibility == Visibility.PRIVATE || community.requiresApproval) "Request to join" else "Join") to true
                }
                NearbyButton(label, onJoin, Modifier.fillMaxWidth(), if (enabled) ButtonVariant.Secondary else ButtonVariant.Ghost, enabled = enabled, compact = true)
            }
        }
    }
}

@Composable
fun PlaceCard(place: Place, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp = 200.dp) {
    val c = NearbyTheme.colors
    Column(modifier.width(width).clip(Radius.card).background(c.surface).border(1.dp, c.border, Radius.card).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().height(110.dp)) {
            CoverImage(place.photoUrl, place.category?.let { placeCategory(it) }, null, Modifier.fillMaxSize(), iconSize = 30.dp)
            if (place.isSample) SampleBadge(Modifier.align(Alignment.TopEnd).padding(8.dp))
        }
        Column(Modifier.padding(12.dp)) {
            Text(asTyped(place.name), style = NearbyTheme.type.label, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (place.rating != null) { Icon(Icons.Outlined.StarOutline, null, tint = c.warning, modifier = Modifier.size(14.dp)); Text(" ${place.rating}", style = NearbyTheme.type.labelSmall, color = c.text); Text(" · ", color = c.textTertiary) }
                Text(Geo.formatKm(place.distanceKm), style = NearbyTheme.type.labelSmall, color = c.textSecondary)
            }
            if (place.upcomingEvents > 0) { Spacer(Modifier.height(4.dp)); Text("${place.upcomingEvents} upcoming", style = NearbyTheme.type.labelSmall, color = c.accent) }
        }
    }
}

private fun placeCategory(googleType: String) = when {
    "park" in googleType -> "outdoors"; "stadium" in googleType || "sports" in googleType || "gym" in googleType -> "sports"
    "cafe" in googleType || "restaurant" in googleType -> "food"; "museum" in googleType || "gallery" in googleType -> "art"
    "library" in googleType -> "education"; else -> "social"
}

@Composable
fun UserRow(user: UserSummary, modifier: Modifier = Modifier, subtitle: String? = null, onClick: () -> Unit = {}, trailing: @Composable (() -> Unit)? = null) {
    val c = NearbyTheme.colors
    Row(modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Spacing.gutter, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(user.avatarUrl, user.fullName, 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(asTyped(user.fullName), style = NearbyTheme.type.label, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (user.isVerified) { Spacer(Modifier.width(4.dp)); Icon(Icons.Filled.Verified, "Verified", tint = c.accent, modifier = Modifier.size(14.dp)) }
            }
            val sub = subtitle ?: user.username?.let { "@$it" }
            if (sub != null) Text(sub, style = NearbyTheme.type.bodySmall, color = c.textSecondary, maxLines = 1)
        }
        trailing?.invoke()
    }
}

/** Profile summary card (used in attendee lists, search, organizer blocks). */
@Composable
fun ProfileCard(name: String, username: String?, avatar: String?, bio: String?, stats: List<Pair<String, String>>, modifier: Modifier = Modifier,
                verified: Boolean = false, action: @Composable (() -> Unit)? = null) {
    val c = NearbyTheme.colors
    Column(modifier.fillMaxWidth().clip(Radius.card).background(c.surface).border(1.dp, c.border, Radius.card).padding(Spacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(avatar, name, 56.dp, ring = true)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = NearbyTheme.type.titleSmall, color = c.text)
                    if (verified) { Spacer(Modifier.width(4.dp)); Icon(Icons.Filled.Verified, "Verified", tint = c.accent, modifier = Modifier.size(16.dp)) }
                }
                if (username != null) Text(asTyped("@$username"), style = NearbyTheme.type.bodySmall, color = c.textSecondary)
            }
            action?.invoke()
        }
        if (!bio.isNullOrBlank()) { Spacer(Modifier.height(10.dp)); Text(bio, style = NearbyTheme.type.bodySmall, color = c.textSecondary, maxLines = 3) }
        if (stats.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) { stats.forEach { (v, l) -> StatBlock(v, l) } }
        }
    }
}
