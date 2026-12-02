package com.aldlelah.flightsim

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** محطة واحدة داخل جولة مخصصة يصنعها المستخدم بنفسه. */
data class CustomTourStop(val name: String, val lat: Double, val lon: Double)

/** جولة مخصصة بالكامل: اسم يختاره المستخدم + قائمة المحطات بالترتيب الذي أضافها به. */
data class CustomTour(val name: String, val stops: List<CustomTourStop>)

/**
 * جولات مخصصة يصنعها المستخدم بنفسه من مواقعه المفضلة المحفوظة مسبقاً — بنفس طريقة تخزين
 * FavoritesStore (مصفوفة JSON صغيرة في SharedPreferences)، بلا أي اتصال شبكة.
 */
object CustomToursStore {
    private const val PREFS = "custom_tours_prefs"
    private const val KEY = "custom_tours_json"

    fun list(context: Context): List<CustomTour> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val stopsArr = o.getJSONArray("stops")
                val stops = (0 until stopsArr.length()).map { j ->
                    val s = stopsArr.getJSONObject(j)
                    CustomTourStop(s.getString("name"), s.getDouble("lat"), s.getDouble("lon"))
                }
                CustomTour(o.getString("name"), stops)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun add(context: Context, tour: CustomTour) {
        val current = list(context).filterNot { it.name == tour.name }.toMutableList()
        current.add(tour)
        save(context, current)
    }

    fun remove(context: Context, name: String) {
        val current = list(context).filterNot { it.name == name }
        save(context, current)
    }

    private fun save(context: Context, tours: List<CustomTour>) {
        val arr = JSONArray()
        for (t in tours) {
            val o = JSONObject()
            o.put("name", t.name)
            val stopsArr = JSONArray()
            for (s in t.stops) {
                val so = JSONObject()
                so.put("name", s.name)
                so.put("lat", s.lat)
                so.put("lon", s.lon)
                stopsArr.put(so)
            }
            o.put("stops", stopsArr)
            arr.put(o)
        }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
