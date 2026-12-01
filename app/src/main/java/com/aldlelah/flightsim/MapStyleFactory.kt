package com.aldlelah.flightsim

/**
 * Builds the MapLibre style used by the flight simulator:
 *  - Esri World Imagery as the raster satellite base (free tier, attribution required).
 *  - OpenFreeMap's free OSM vector tiles, rendered as flat colored shapes (roads as lines,
 *    buildings as simple extruded boxes) so streets/buildings stay crisp at any zoom instead
 *    of relying on photo resolution alone.
 */
object MapStyleFactory {

    fun styleJson(): String = """
    {
      "version": 8,
      "name": "aldlelah-flight-sim",
      "glyphs": "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
      "sources": {
        "esri-satellite": {
          "type": "raster",
          "tiles": [
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"
          ],
          "tileSize": 256,
          "maxzoom": 17,
          "attribution": "Esri, Maxar, Earthstar Geographics, GIS User Community"
        },
        "ofm": {
          "type": "vector",
          "url": "https://tiles.openfreemap.org/planet",
          "attribution": "© OpenStreetMap contributors, OpenFreeMap"
        }
      },
      "layers": [
        {
          "id": "land-fill-background",
          "type": "background",
          "paint": { "background-color": "#cbb88f" }
        },
        {
          "id": "esri-satellite-layer",
          "type": "raster",
          "source": "esri-satellite",
          "minzoom": 0,
          "maxzoom": 22
        },
        {
          "id": "water-fill",
          "type": "fill",
          "source": "ofm",
          "source-layer": "water",
          "paint": { "fill-color": "#1f6fa8", "fill-opacity": 0.55 }
        },
        {
          "id": "roads-line",
          "type": "line",
          "source": "ofm",
          "source-layer": "transportation",
          "layout": { "line-cap": "round", "line-join": "round" },
          "paint": {
            "line-color": "#ffffff",
            "line-opacity": 0.85,
            "line-width": ["interpolate", ["linear"], ["zoom"], 9, 0.6, 14, 1.6, 18, 4.0]
          }
        },
        {
          "id": "buildings-3d",
          "type": "fill-extrusion",
          "source": "ofm",
          "source-layer": "building",
          "minzoom": 13,
          "paint": {
            "fill-extrusion-color": "#d8c9a3",
            "fill-extrusion-height": 14.0,
            "fill-extrusion-opacity": 0.9
          }
        }
      ]
    }
    """.trimIndent()
}
