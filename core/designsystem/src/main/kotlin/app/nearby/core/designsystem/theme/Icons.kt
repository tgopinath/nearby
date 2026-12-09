package app.nearby.core.designsystem.theme

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector

/** Icon system: one place maps category keys → vectors and → cover gradients. */
object NearbyIcons {
    fun category(slug: String?): ImageVector = when (slug) {
        "sports" -> Icons.Outlined.SportsBasketball
        "cricket" -> Icons.Outlined.SportsCricket
        "football" -> Icons.Outlined.SportsSoccer
        "badminton", "pickleball" -> Icons.Outlined.SportsTennis
        "running" -> Icons.AutoMirrored.Outlined.DirectionsRun
        "cycling" -> Icons.AutoMirrored.Outlined.DirectionsBike
        "fitness" -> Icons.Outlined.FitnessCenter
        "music" -> Icons.Outlined.MusicNote
        "dance" -> Icons.Outlined.Nightlife
        "movies" -> Icons.Outlined.Movie
        "food" -> Icons.Outlined.Restaurant
        "travel" -> Icons.Outlined.Luggage
        "photography" -> Icons.Outlined.PhotoCamera
        "technology" -> Icons.Outlined.Memory
        "startups" -> Icons.Outlined.RocketLaunch
        "gaming" -> Icons.Outlined.SportsEsports
        "education" -> Icons.Outlined.School
        "art" -> Icons.Outlined.Palette
        "volunteering" -> Icons.Outlined.VolunteerActivism
        "networking" -> Icons.Outlined.Handshake
        "outdoors" -> Icons.Outlined.Landscape
        "festivals" -> Icons.Outlined.Celebration
        "cultural" -> Icons.Outlined.TheaterComedy
        "workshops" -> Icons.Outlined.Construction
        "exhibitions" -> Icons.Outlined.Museum
        else -> Icons.Outlined.Groups
    }

    /** Hand-tuned two-stop gradients so covers without photos still look intentional. */
    fun coverColors(slug: String?): List<Color> = when (slug) {
        "sports", "cricket", "football", "badminton", "pickleball" -> listOf(Color(0xFF0F766E), Color(0xFF34D399))
        "running", "cycling", "fitness" -> listOf(Color(0xFFEA580C), Color(0xFFFBBF24))
        "music", "dance", "festivals" -> listOf(Color(0xFF6D28D9), Color(0xFFEC4899))
        "movies", "cultural", "art", "exhibitions" -> listOf(Color(0xFF9F1239), Color(0xFFFB7185))
        "food" -> listOf(Color(0xFFB45309), Color(0xFFF97316))
        "travel", "outdoors", "photography" -> listOf(Color(0xFF075985), Color(0xFF38BDF8))
        "technology", "startups", "gaming" -> listOf(Color(0xFF3730A3), Color(0xFF8B5CF6))
        "education", "workshops" -> listOf(Color(0xFF1E40AF), Color(0xFF22D3EE))
        "volunteering", "networking", "social" -> listOf(Color(0xFF7C2D12), Color(0xFFFF7A59))
        else -> listOf(Color(0xFF4C1D95), Color(0xFFFF7A59))
    }
}
