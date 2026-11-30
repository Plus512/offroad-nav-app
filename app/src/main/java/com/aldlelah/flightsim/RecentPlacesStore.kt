package com.aldlelah.flightsim

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The last 10 places actually traveled to (instant travel or autopilot arrival), most recent
 * first — automatic and capped, unlike the favorites list, so flying somewhere once doesn't
 * require a deliberate "save" just to be able to glance back at where you just came from.
 */
object RecentPlacesStore {
    private const val PREFS = "favorites_prefs"
    private const val KEY = "recent_json"
    private const val MAX_ENTRIES = 10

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

    fun record(context: Context, place: FavoritePlace) {
        val current = list(context).toMutableList()
        // Move an existing entry for the same spot to the front instead of duplicating it.
        current.removeAll { Math.abs(it.lat - place.lat) < 0.0005 && Math.abs(it.lon - place.lon) < 0.0005 }
        current.add(0, place)
        while (current.size > MAX_ENTRIES) current.removeAt(current.size - 1)
        val arr = JSONArray()
        for (p in current) {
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
