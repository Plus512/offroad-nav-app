package com.aldlelah.flightsim

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import android.os.Looper
import java.io.File

/** A place name read from the bundled desert-locations database (the same data used by
 *  "الدليلة بلس"): a wadi, well, settlement, or other named landmark with no online equivalent
 *  in OpenStreetMap/Nominatim. */
data class LocalPlace(val title: String, val lat: Double, val lon: Double)

/**
 * Reads the large (~412k row) SQLite database of Arabic desert place names bundled as an asset
 * (app/src/main/assets/locations.db — carried over from the "الدليلة بلس" project, same schema:
 * a single `locations` table with title/latitude/longitude). Android can't query a database
 * file directly from the APK's assets, so it's copied once to the app's private databases
 * folder on first use, then opened read-only from there.
 *
 * All work (the one-time copy and every query) runs on a background thread — this file is 20MB
 * and the table has ~412k rows, both too slow for the main thread — with results delivered back
 * via a Handler, the same async-callback shape NominatimClient already uses.
 */
object LocationsDbHelper {
    private const val ASSET_NAME = "locations.db"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerThread = java.util.concurrent.Executors.newSingleThreadExecutor()

    @Volatile private var db: SQLiteDatabase? = null

    private fun open(context: Context): SQLiteDatabase? {
        db?.let { return it }
        return try {
            val dest = context.getDatabasePath(ASSET_NAME)
            if (!dest.exists()) {
                dest.parentFile?.mkdirs()
                context.assets.open(ASSET_NAME).use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
            }
            SQLiteDatabase.openDatabase(dest.path, null, SQLiteDatabase.OPEN_READONLY).also { db = it }
        } catch (_: Exception) {
            null
        }
    }

    /** Name search for the search dialog — a plain substring match since the data is short
     *  Arabic place names, not addresses (so no real "ranking" beyond shortest-name-first, which
     *  tends to surface the well-known name over a longer compound one). */
    fun search(context: Context, query: String, limit: Int = 25, onResult: (List<LocalPlace>) -> Unit) {
        val appContext = context.applicationContext
        workerThread.execute {
            val result = try {
                val database = open(appContext)
                if (database == null || query.isBlank()) {
                    emptyList()
                } else {
                    val places = ArrayList<LocalPlace>()
                    database.rawQuery(
                        "SELECT title, latitude, longitude FROM locations WHERE title LIKE ? " +
                            "ORDER BY LENGTH(title) ASC LIMIT ?",
                        arrayOf("%$query%", limit.toString())
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            places.add(
                                LocalPlace(
                                    cursor.getString(0) ?: continue,
                                    cursor.getDouble(1),
                                    cursor.getDouble(2)
                                )
                            )
                        }
                    }
                    places
                }
            } catch (_: Exception) {
                emptyList()
            }
            mainHandler.post { onResult(result) }
        }
    }

    /** Points to draw on the map for the area currently in view — capped at [limit] so a wide,
     *  zoomed-out view over a dense area can't dump thousands of labels on screen at once. */
    fun pointsInBounds(
        context: Context,
        minLat: Double, maxLat: Double, minLon: Double, maxLon: Double,
        limit: Int = 350,
        onResult: (List<LocalPlace>) -> Unit
    ) {
        val appContext = context.applicationContext
        workerThread.execute {
            val result = try {
                val database = open(appContext)
                if (database == null) {
                    emptyList()
                } else {
                    val places = ArrayList<LocalPlace>()
                    database.rawQuery(
                        "SELECT title, latitude, longitude FROM locations " +
                            "WHERE latitude BETWEEN ? AND ? AND longitude BETWEEN ? AND ? LIMIT ?",
                        arrayOf(minLat.toString(), maxLat.toString(), minLon.toString(), maxLon.toString(), limit.toString())
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            places.add(
                                LocalPlace(
                                    cursor.getString(0) ?: continue,
                                    cursor.getDouble(1),
                                    cursor.getDouble(2)
                                )
                            )
                        }
                    }
                    places
                }
            } catch (_: Exception) {
                emptyList()
            }
            mainHandler.post { onResult(result) }
        }
    }

    /** Nearest named place to (lat, lon) within a small search box — used for the flight
     *  attendant voice's periodic "نحن الآن فوق منطقة كذا" announcements during an autopilot
     *  flight. [radiusDeg] bounds the search box (≈39km per 0.35° near the equator); returns
     *  null via [onResult] if nothing in the bundled database falls inside it. */
    fun nearestPlace(
        context: Context,
        lat: Double, lon: Double,
        radiusDeg: Double = 0.35,
        onResult: (LocalPlace?) -> Unit
    ) {
        val appContext = context.applicationContext
        workerThread.execute {
            val result = try {
                val database = open(appContext)
                if (database == null) {
                    null
                } else {
                    var best: LocalPlace? = null
                    var bestDistSq = Double.MAX_VALUE
                    database.rawQuery(
                        "SELECT title, latitude, longitude FROM locations " +
                            "WHERE latitude BETWEEN ? AND ? AND longitude BETWEEN ? AND ? LIMIT 3000",
                        arrayOf(
                            (lat - radiusDeg).toString(), (lat + radiusDeg).toString(),
                            (lon - radiusDeg).toString(), (lon + radiusDeg).toString()
                        )
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            val title = cursor.getString(0) ?: continue
                            val pLat = cursor.getDouble(1)
                            val pLon = cursor.getDouble(2)
                            val dLat = pLat - lat
                            val dLon = pLon - lon
                            val distSq = dLat * dLat + dLon * dLon
                            if (distSq < bestDistSq) {
                                bestDistSq = distSq
                                best = LocalPlace(title, pLat, pLon)
                            }
                        }
                    }
                    best
                }
            } catch (_: Exception) {
                null
            }
            mainHandler.post { onResult(result) }
        }
    }
}
