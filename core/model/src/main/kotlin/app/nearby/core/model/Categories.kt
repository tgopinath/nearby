package app.nearby.core.model

/** Matches public.categories. `icon` is a design-system icon key. */
data class Category(val slug: String, val label: String, val icon: String, val parent: String? = null)

object Categories {
    val all: List<Category> = listOf(
        Category("sports", "Sports", "sports"),
        Category("cricket", "Cricket", "cricket", "sports"),
        Category("football", "Football", "football", "sports"),
        Category("badminton", "Badminton", "badminton", "sports"),
        Category("pickleball", "Pickleball", "pickleball", "sports"),
        Category("running", "Running", "running", "sports"),
        Category("cycling", "Cycling", "cycling", "sports"),
        Category("fitness", "Fitness", "fitness", "sports"),
        Category("music", "Music", "music"),
        Category("dance", "Dance", "dance", "music"),
        Category("movies", "Movies", "movies"),
        Category("food", "Food", "food"),
        Category("travel", "Travel", "travel", "outdoors"),
        Category("photography", "Photography", "photography", "outdoors"),
        Category("technology", "Technology", "technology"),
        Category("startups", "Startups", "startups", "technology"),
        Category("gaming", "Gaming", "gaming", "technology"),
        Category("education", "Education", "education"),
        Category("art", "Art", "art"),
        Category("volunteering", "Volunteering", "volunteering", "social"),
        Category("networking", "Networking", "networking", "social"),
        Category("outdoors", "Outdoor activities", "outdoors"),
        Category("festivals", "Festivals", "festivals", "social"),
        Category("cultural", "Cultural", "cultural", "social"),
        Category("workshops", "Workshops", "workshops"),
        Category("exhibitions", "Exhibitions", "exhibitions"),
        Category("social", "Social", "social"),
    )
    private val bySlug = all.associateBy { it.slug }
    fun of(slug: String?): Category = bySlug[slug] ?: Category(slug ?: "social", (slug ?: "Social").replaceFirstChar { it.uppercase() }, "social")

    /** Interests offered during onboarding (spec §3). */
    val interests: List<Category> = listOf(
        "sports", "cricket", "football", "badminton", "pickleball", "running", "cycling", "fitness", "music", "dance",
        "movies", "food", "travel", "photography", "technology", "startups", "gaming", "education", "art", "volunteering",
        "networking", "outdoors",
    ).map { of(it) }

    /** Home category chips (spec §5). `null` slug = All. */
    val homeChips: List<Pair<String?, String>> = listOf(
        null to "All", "sports" to "Sports", "music" to "Music", "food" to "Food", "travel" to "Travel",
        "fitness" to "Fitness", "technology" to "Tech", "social" to "Social", "outdoors" to "Outdoors",
    )

    /** Expands a parent to itself + children, mirroring the server's parent_slug match. */
    fun expand(slug: String): Set<String> = setOf(slug) + all.filter { it.parent == slug }.map { it.slug }
}
