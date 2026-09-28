package com.dronemini3.minimission.mission

import org.json.JSONArray
import org.json.JSONObject

/** Zapis misji jako JSON. Pole "version" pozwoli pozniej migrowac stary format. */
object MissionJson {

    private const val VERSION = 1

    fun toJson(m: Mission): String = JSONObject().apply {
        put("version", VERSION)
        put("name", m.name)
        put("finishAction", m.finishAction.name)
        put("waypoints", JSONArray().apply {
            m.waypoints.forEach { wp ->
                put(JSONObject().apply {
                    put("lat", wp.lat)
                    put("lng", wp.lng)
                    put("altitude", wp.altitude)
                    put("speed", wp.speed)
                })
            }
        })
    }.toString(2)

    /** @throws IllegalArgumentException przy blednym/nieobslugiwanym pliku. */
    fun fromJson(text: String): Mission {
        val o = try {
            JSONObject(text)
        } catch (e: org.json.JSONException) {
            throw IllegalArgumentException("Niepoprawny JSON misji", e)
        }
        val version = o.optInt("version", -1)
        require(version == VERSION) { "Nieobslugiwana wersja pliku misji: $version" }
        val arr = o.getJSONArray("waypoints")
        val waypoints = (0 until arr.length()).map { i ->
            val w = arr.getJSONObject(i)
            Waypoint(
                lat = w.getDouble("lat"),
                lng = w.getDouble("lng"),
                // Clamp: plik mogl byc edytowany recznie - nie ufamy wartosciom spoza limitow.
                altitude = MissionLimits.clampAltitude(w.getDouble("altitude")),
                speed = MissionLimits.clampSpeed(w.getDouble("speed")),
            )
        }
        val finish = runCatching { FinishAction.valueOf(o.optString("finishAction")) }
            .getOrDefault(FinishAction.RETURN_HOME)
        return Mission(name = o.optString("name", ""), waypoints = waypoints, finishAction = finish)
    }
}
