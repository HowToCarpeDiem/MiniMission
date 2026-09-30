package com.dronemini3.minimission.mission

import org.json.JSONArray
import org.json.JSONObject

/**
 * Zapis misji jako JSON. Pole "version" pozwala czytac starsze pliki.
 * v1: punkty (lat, lng, altitude, speed). v2: + gimbalPitch, photoIntervalM, photoIntervalSec, photoAtWaypoint, survey.
 */
object MissionJson {

    private const val VERSION = 2
    private val SUPPORTED = 1..VERSION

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
                    wp.gimbalPitch?.let { put("gimbalPitch", it) }
                    wp.photoIntervalM?.let { put("photoIntervalM", it) }
                    wp.photoIntervalSec?.let { put("photoIntervalSec", it) }
                    if (wp.photoAtWaypoint) put("photoAtWaypoint", true)
                })
            }
        })
        m.survey?.let { put("survey", surveyToJson(it)) }
    }.toString(2)

    /** @throws IllegalArgumentException przy blednym/nieobslugiwanym pliku. */
    fun fromJson(text: String): Mission {
        val o = try {
            JSONObject(text)
        } catch (e: org.json.JSONException) {
            throw IllegalArgumentException("Niepoprawny JSON misji", e)
        }
        val version = o.optInt("version", -1)
        require(version in SUPPORTED) { "Nieobslugiwana wersja pliku misji: $version" }
        val arr = o.getJSONArray("waypoints")
        val waypoints = (0 until arr.length()).map { i ->
            val w = arr.getJSONObject(i)
            Waypoint(
                lat = w.getDouble("lat"),
                lng = w.getDouble("lng"),
                // Clamp: plik mogl byc edytowany recznie - nie ufamy wartosciom spoza limitow.
                altitude = MissionLimits.clampAltitude(w.getDouble("altitude")),
                speed = MissionLimits.clampSpeed(w.getDouble("speed")),
                gimbalPitch = w.optDoubleOrNull("gimbalPitch")?.let(MissionLimits::clampGimbalPitch),
                photoIntervalM = w.optDoubleOrNull("photoIntervalM")?.takeIf { it > 0 },
                photoIntervalSec = w.optDoubleOrNull("photoIntervalSec")?.takeIf { it > 0 },
                photoAtWaypoint = w.optBoolean("photoAtWaypoint", false),
            )
        }
        val finish = runCatching { FinishAction.valueOf(o.optString("finishAction")) }
            .getOrDefault(FinishAction.RETURN_HOME)
        val survey = o.optJSONObject("survey")?.let { runCatching { surveyFromJson(it) }.getOrNull() }
        return Mission(name = o.optString("name", ""), waypoints = waypoints, finishAction = finish, survey = survey)
    }

    private fun surveyToJson(s: SurveyPlan) = JSONObject().apply {
        put("polygon", JSONArray().apply {
            s.polygon.forEach { put(JSONObject().put("lat", it.lat).put("lng", it.lng)) }
        })
        val p = s.params
        put("params", JSONObject().apply {
            put("altitude", p.altitude)
            put("speed", p.speed)
            put("gimbalPitch", p.gimbalPitch)
            put("frontOverlap", p.frontOverlap)
            put("sideOverlap", p.sideOverlap)
            put("directionDeg", p.directionDeg)
            put("crossGrid", p.crossGrid)
        })
    }

    private fun surveyFromJson(o: JSONObject): SurveyPlan {
        val arr = o.getJSONArray("polygon")
        val polygon = (0 until arr.length()).map { i ->
            arr.getJSONObject(i).let { GeoPoint(it.getDouble("lat"), it.getDouble("lng")) }
        }
        val p = o.getJSONObject("params")
        val d = SurveyParams()
        return SurveyPlan(
            polygon,
            SurveyParams(
                altitude = p.optDouble("altitude", d.altitude),
                speed = p.optDouble("speed", d.speed),
                gimbalPitch = p.optDouble("gimbalPitch", d.gimbalPitch),
                frontOverlap = p.optDouble("frontOverlap", d.frontOverlap),
                sideOverlap = p.optDouble("sideOverlap", d.sideOverlap),
                directionDeg = p.optDouble("directionDeg", d.directionDeg),
                crossGrid = p.optBoolean("crossGrid", d.crossGrid),
            ),
        )
    }

    private fun JSONObject.optDoubleOrNull(key: String): Double? =
        if (has(key) && !isNull(key)) getDouble(key) else null
}
