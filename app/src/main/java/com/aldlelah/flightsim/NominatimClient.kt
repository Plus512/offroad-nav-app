package com.aldlelah.flightsim

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class SearchPlace(val displayName: String, val lat: Double, val lon: Double)

/**
 * Free OpenStreetMap geocoding (Nominatim). Must send a descriptive User-Agent and stay
 * within Nominatim's usage policy (low volume, no bulk use) — fine for on-demand search here.
 */
object NominatimClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val mainHandler = Handler(Looper.getMainLooper())

    fun search(query: String, onResult: (List<SearchPlace>) -> Unit, onError: (String) -> Unit) {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://nominatim.openstreetmap.org/search?format=json&limit=8&q=$encoded"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "AldlelahFlightSim/1.0 (contact: aldlelah app)")
            .build()

        client.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) {
                mainHandler.post { onError(e.message ?: "network error") }
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        mainHandler.post { onError("HTTP ${resp.code}") }
                        return
                    }
                    try {
                        val body = resp.body?.string().orEmpty()
                        val arr = JSONArray(body)
                        // Nominatim often ranks a broad administrative boundary (e.g. "Amman
                        // Governorate") above the actual city/town point for the same name —
                        // and that boundary's centroid can land far out in empty desert, away
                        // from the real city center. Push pure administrative-boundary results
                        // below real place nodes (city/town/village/...) so picking "the first
                        // result" lands you in the actual place, not an arbitrary region centroid.
                        data class Ranked(val place: SearchPlace, val priority: Int)
                        val ranked = ArrayList<Ranked>()
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            val cls = obj.optString("class")
                            val typ = obj.optString("type")
                            val priority = when {
                                cls == "place" -> 0
                                cls == "boundary" && typ == "administrative" -> 2
                                else -> 1
                            }
                            ranked.add(
                                Ranked(
                                    SearchPlace(
                                        displayName = obj.optString("display_name"),
                                        lat = obj.getString("lat").toDouble(),
                                        lon = obj.getString("lon").toDouble()
                                    ),
                                    priority
                                )
                            )
                        }
                        val places = ranked.sortedBy { it.priority }.map { it.place }
                        mainHandler.post { onResult(places) }
                    } catch (e: Exception) {
                        mainHandler.post { onError(e.message ?: "parse error") }
                    }
                }
            }
        })
    }

    /**
     * Reverse geocoding: given a tapped point with no known landmark nearby, at least resolve
     * which town/city/region it's in, instead of leaving the user with bare coordinates.
     * zoom=10 asks Nominatim for city/town-level detail rather than a precise street address,
     * which fits a quick "what area is this" tap better than a full address.
     */
    fun reverseGeocode(lat: Double, lon: Double, onResult: (String?) -> Unit, onError: (String) -> Unit) {
        val url = "https://nominatim.openstreetmap.org/reverse?format=json&zoom=10&addressdetails=1" +
            "&lat=$lat&lon=$lon"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "AldlelahFlightSim/1.0 (contact: aldlelah app)")
            .build()

        client.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) {
                mainHandler.post { onError(e.message ?: "network error") }
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        mainHandler.post { onError("HTTP ${resp.code}") }
                        return
                    }
                    try {
                        val body = resp.body?.string().orEmpty()
                        val obj = JSONObject(body)
                        val address = obj.optJSONObject("address")
                        fun field(key: String): String? =
                            address?.optString(key)?.takeIf { it.isNotBlank() }
                        val name = field("city") ?: field("town") ?: field("village")
                            ?: field("suburb") ?: field("county") ?: field("state")
                            ?: obj.optString("display_name").split(",").firstOrNull()?.trim()
                                ?.takeIf { it.isNotBlank() }
                        mainHandler.post { onResult(name) }
                    } catch (e: Exception) {
                        mainHandler.post { onError(e.message ?: "parse error") }
                    }
                }
            }
        })
    }
}
