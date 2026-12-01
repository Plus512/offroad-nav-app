package com.aldlelah.flightsim

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A saved favorite place the user can jump back to without searching again. */
data class FavoritePlace(val name: String, val lat: Double, val lon: Double)

/**
 * Minimal favorites storage backed by SharedPreferences, holding a small JSON array.
 * No external dependency needed — org.json ships with Android.
 */
object FavoritesStore {
    private const val PREFS = "favorites_prefs"
    private const val KEY = "favorites_json"

    fun list(context: Context): List<FavoritePlace> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                FavoritePlace(o.getString("name"), o.getDouble("lat"), o.getDouble("lon"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun contains(context: Context, lat: Double, lon: Double): Boolean =
        list(context).any { isSameSpot(it.lat, it.lon, lat, lon) }

    fun add(context: Context, place: FavoritePlace) {
        val current = list(context).toMutableList()
        if (current.any { isSameSpot(it.lat, it.lon, place.lat, place.lon) }) return
        current.add(place)
        save(context, current)
    }

    fun remove(context: Context, place: FavoritePlace) {
        val current = list(context).filterNot { isSameSpot(it.lat, it.lon, place.lat, place.lon) }
        save(context, current)
    }

    /** Lets the user give a saved favorite a clearer name than whatever it was first saved
     *  under (a search result's full raw address, a reverse-geocoded area name, etc). */
    fun rename(context: Context, place: FavoritePlace, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val current = list(context).map {
            if (isSameSpot(it.lat, it.lon, place.lat, place.lon)) it.copy(name = trimmed) else it
        }
        save(context, current)
    }

    private fun isSameSpot(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Boolean =
        Math.abs(lat1 - lat2) < 0.0005 && Math.abs(lon1 - lon2) < 0.0005

    /** The full favorites list as a plain JSON string, for backing up/sharing to another device. */
    fun exportJson(context: Context): String {
        val arr = JSONArray()
        for (p in list(context)) {
            val o = JSONObject()
            o.put("name", p.name)
            o.put("lat", p.lat)
            o.put("lon", p.lon)
            arr.put(o)
        }
        return arr.toString(2)
    }

    /** Merges places from a previously-exported JSON string into the current favorites.
     *  Returns how many new places were actually added (duplicates by location are skipped). */
    fun importJson(context: Context, json: String): Int {
        val arr = try {
            JSONArray(json)
        } catch (_: Exception) {
            return -1
        }
        var added = 0
        for (i in 0 until arr.length()) {
            try {
                val o = arr.getJSONObject(i)
                val place = FavoritePlace(o.getString("name"), o.getDouble("lat"), o.getDouble("lon"))
                val before = list(context).size
                add(context, place)
                if (list(context).size > before) added++
            } catch (_: Exception) {
                // skip malformed entries, keep importing the rest
            }
        }
        return added
    }

    private fun save(context: Context, places: List<FavoritePlace>) {
        val arr = JSONArray()
        for (p in places) {
            val o = JSONObject()
            o.put("name", p.name)
            o.put("lat", p.lat)
            o.put("lon", p.lon)
            arr.put(o)
        }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
