package app.nearby.core.model

import java.time.Duration
import java.time.Instant

/**
 * "For you": ranks nearby events on the device from signals the app already has: the interests on the
 * user's profile, the categories of events they have RSVP'd to or saved, people they follow who are going,
 * distance and how soon it starts. Nothing is sent anywhere; the score only reorders what the feed returned.
 * Every pick carries a plain reason so the user can see why it was suggested.
 */
object ForYou {
    data class Pick(val event: EventSummary, val score: Double, val reason: String)

    fun rank(
        events: List<EventSummary>,
        interests: Collection<String>,
        history: Collection<EventSummary>,
        now: Instant = Instant.now(),
        limit: Int = 10,
    ): List<Pick> {
        val liked = history.groupingBy { it.category }.eachCount()
        val seen = history.map { it.id }.toSet()
        val interestSet = interests.toSet()
        return events.asSequence()
            .filter { it.id !in seen && it.myRsvp == null && it.status == "published" && it.startTime.isAfter(now) && !it.isFull }
            .map { e ->
                val fromHistory = liked[e.category] ?: 0
                val interest = e.category in interestSet
                val hours = Duration.between(now, e.startTime).toHours().coerceAtLeast(0)
                var score = 0.0
                if (interest) score += 3.0
                score += minOf(fromHistory, 3) * 1.5
                score += minOf(e.friendsGoing, 3) * 2.0
                if (e.isSaved) score += 1.0
                e.distanceKm?.let { score += (1.0 - (it / 25.0)).coerceIn(0.0, 1.0) }
                score += when { hours <= 48 -> 1.0; hours <= 24 * 7 -> 0.5; else -> 0.0 }
                score += minOf(e.goingCount, 200) / 200.0
                val label = Categories.of(e.category).label.lowercase()
                val reason = when {
                    e.friendsGoing > 0 -> if (e.friendsGoing == 1) "Someone you follow is going" else "${e.friendsGoing} people you follow are going"
                    fromHistory > 0 -> "You've been to $label events"
                    interest -> "You're into $label"
                    else -> "Popular near you"
                }
                Pick(e, score, reason)
            }
            .filter { it.score >= 2.0 }
            .sortedByDescending { it.score }
            .take(limit)
            .toList()
    }
}
