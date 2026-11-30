package com.aldlelah.flightsim

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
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
                        val places = ArrayList<SearchPlace>()
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            places.add(
                                SearchPlace(
                                    displayName = obj.optString("display_name"),
                                    lat = obj.getString("lat").toDouble(),
                                    lon = obj.getString("lon").toDouble()
                                )
                            )
                        }
                        mainHandler.post { onResult(places) }
                    } catch (e: Exception) {
                        mainHandler.post { onError(e.message ?: "parse error") }
                    }
                }
            }
        })
    }
}
