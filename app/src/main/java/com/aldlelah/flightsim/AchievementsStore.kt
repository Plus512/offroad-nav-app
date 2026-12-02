package com.aldlelah.flightsim

import android.content.Context

data class Achievement(val id: String, val title: String, val description: String)

/**
 * A simple, fully local "progress" system — no network, no server leaderboard — just small
 * milestones (places visited, distance flown, flags like a first night flight) persisted in
 * SharedPreferences, so the app has something to celebrate as the user actually uses it.
 */
object AchievementsStore {
    private const val PREFS = "app_prefs"
    private const val KEY_DISTANCE_KM = "ach_total_km"
    private const val KEY_VISITED = "ach_visited_places"
    private const val KEY_UNLOCKED = "ach_unlocked"
    private const val KEY_FLAGS = "ach_flags"

    // Every achievement the app knows about, in the order they should appear in the dialog.
    // "requires" names either a visit-count threshold, a distance-km threshold, or a flag id —
    // checked generically by isUnlocked() below using the live stats, not stored separately.
    private val ALL: List<Achievement> = listOf(
        Achievement("visit_1", "أول رحلة", "زُرْ أول مكان"),
        Achievement("visit_5", "مستكشف", "زُرْ 5 أماكن مختلفة"),
        Achievement("visit_15", "رحّالة", "زُرْ 15 مكانًا مختلفًا"),
        Achievement("distance_100", "100 كم", "اطرْ مسافة 100 كم إجمالاً"),
        Achievement("distance_1000", "1000 كم", "اطرْ مسافة 1000 كم إجمالاً"),
        Achievement("first_favorite", "أول مفضلة", "احفظ أول موقع في المفضلة"),
        Achievement("night_flight", "طيار ليلي", "حلّق في وضع الليل الدامس"),
        Achievement("fast_arrival", "طيار سريع", "صل لوجهة تبعد 20 كم أو أكثر خلال زمن قياسي")
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun totalDistanceKm(context: Context): Double =
        prefs(context).getFloat(KEY_DISTANCE_KM, 0f).toDouble()

    fun visitedCount(context: Context): Int =
        prefs(context).getStringSet(KEY_VISITED, emptySet())?.size ?: 0

    private fun unlockedIds(context: Context): MutableSet<String> =
        HashSet(prefs(context).getStringSet(KEY_UNLOCKED, emptySet()) ?: emptySet())

    fun isUnlocked(context: Context, id: String): Boolean = id in unlockedIds(context)

    fun allWithStatus(context: Context): List<Pair<Achievement, Boolean>> {
        val unlocked = unlockedIds(context)
        return ALL.map { it to (it.id in unlocked) }
    }

    /** Accumulates distance flown (called every tick) and returns any newly-unlocked
     *  achievements this update caused, so the caller can show a small celebration. */
    fun recordDistanceMeters(context: Context, meters: Double): List<Achievement> {
        if (meters <= 0.0) return emptyList()
        val p = prefs(context)
        val newTotalKm = p.getFloat(KEY_DISTANCE_KM, 0f) + (meters / 1000.0).toFloat()
        p.edit().putFloat(KEY_DISTANCE_KM, newTotalKm).apply()
        val newly = mutableListOf<Achievement>()
        if (newTotalKm >= 100f) tryUnlock(context, "distance_100")?.let { newly.add(it) }
        if (newTotalKm >= 1000f) tryUnlock(context, "distance_1000")?.let { newly.add(it) }
        return newly
    }

    /** Records arriving at a named place (instant travel or autopilot arrival). */
    fun recordVisit(context: Context, placeName: String): List<Achievement> {
        val p = prefs(context)
        val visited = HashSet(p.getStringSet(KEY_VISITED, emptySet()) ?: emptySet())
        if (!visited.add(placeName)) return emptyList() // already counted this exact name
        p.edit().putStringSet(KEY_VISITED, visited).apply()
        val newly = mutableListOf<Achievement>()
        val count = visited.size
        if (count >= 1) tryUnlock(context, "visit_1")?.let { newly.add(it) }
        if (count >= 5) tryUnlock(context, "visit_5")?.let { newly.add(it) }
        if (count >= 15) tryUnlock(context, "visit_15")?.let { newly.add(it) }
        return newly
    }

    /** A one-off flag-based achievement (first favorite saved, flew at night, ...). */
    fun recordFlag(context: Context, achievementId: String): Achievement? = tryUnlock(context, achievementId)

    private fun tryUnlock(context: Context, id: String): Achievement? {
        val p = prefs(context)
        val unlocked = HashSet(p.getStringSet(KEY_UNLOCKED, emptySet()) ?: emptySet())
        if (!unlocked.add(id)) return null // already unlocked before
        p.edit().putStringSet(KEY_UNLOCKED, unlocked).apply()
        return ALL.firstOrNull { it.id == id }
    }
}
