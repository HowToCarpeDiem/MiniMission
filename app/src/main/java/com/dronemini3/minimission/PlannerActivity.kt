package com.dronemini3.minimission

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.RectF
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.dronemini3.minimission.databinding.ActivityPlannerBinding
import com.dronemini3.minimission.mission.FinishAction
import com.dronemini3.minimission.mission.GeoMath
import com.dronemini3.minimission.mission.MissionEditor
import com.dronemini3.minimission.mission.MissionJson
import com.dronemini3.minimission.mission.MissionLimits
import com.dronemini3.minimission.mission.MissionStore
import com.dronemini3.minimission.mission.stats
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.color
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.switchCase
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.textAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textFont
import org.maplibre.android.style.layers.PropertyFactory.textIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.io.File
import java.util.Locale

/**
 * Planer trasy: mapa, dodawanie/edycja punktow, zapis/odczyt misji.
 * Cala logika edycji siedzi w [MissionEditor]; tu jest tylko mapa i UI.
 */
class PlannerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlannerBinding
    private lateinit var store: MissionStore
    private val editor = MissionEditor()

    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var moveMode = false
    private var satellite = false

    private val prefs by lazy { getSharedPreferences("planner", MODE_PRIVATE) }
    private val draftFile by lazy { File(filesDir, "draft.json") }

    private val locationPermission =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            if (grants.values.any { it }) enableLocation(centerOnFix = true)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this)
        binding = ActivityPlannerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = MissionStore(filesDir)
        restoreState()

        binding.mapView.onCreate(savedInstanceState)
        binding.mapView.getMapAsync { m ->
            map = m
            m.uiSettings.isRotateGesturesEnabled = false // polnoc zawsze u gory - prosciej przy planowaniu
            restoreCamera(m)
            m.setStyle(Style.Builder().fromUri(STYLE_URL)) { s ->
                style = s
                setupLayers(s)
                m.addOnMapClickListener { onMapClick(it) }
                refresh()
                updateDroneMarker(TelemetryMonitor.live.value)
                if (hasLocationPermission()) enableLocation(centerOnFix = !prefs.contains(PREF_CAM_LAT))
                else requestLocationPermission()
            }
        }

        setupButtons()
        TelemetryMonitor.live.observe(this) { updateDroneMarker(it) }
        refresh()
    }

    // ---------- Mapa ----------

    private fun setupLayers(s: Style) {
        s.addSource(RasterSource(SRC_SATELLITE, TileSet("tileset", ESRI_URL), 256))
        s.addLayer(
            RasterLayer(LYR_SATELLITE, SRC_SATELLITE)
                .withProperties(visibility(if (satellite) Property.VISIBLE else Property.NONE))
        )

        s.addSource(GeoJsonSource(SRC_ROUTE))
        s.addSource(GeoJsonSource(SRC_WAYPOINTS))
        s.addSource(GeoJsonSource(SRC_AIRCRAFT))

        s.addLayer(LineLayer(LYR_ROUTE, SRC_ROUTE).withProperties(lineColor(ROUTE_COLOR), lineWidth(3f)))
        s.addLayer(
            CircleLayer(LYR_WAYPOINTS, SRC_WAYPOINTS).withProperties(
                circleRadius(13f),
                circleColor(switchCase(eq(get("selected"), literal(true)), color(SELECTED_COLOR), color(WAYPOINT_COLOR))),
                circleStrokeWidth(2f),
                circleStrokeColor(Color.WHITE),
            )
        )
        s.addLayer(labelLayer(LYR_WAYPOINT_LABELS, SRC_WAYPOINTS))

        s.addLayer(
            CircleLayer(LYR_AIRCRAFT, SRC_AIRCRAFT).withProperties(
                circleRadius(11f),
                circleColor(switchCase(eq(get("kind"), literal("drone")), color(DRONE_COLOR), color(HOME_COLOR))),
                circleStrokeWidth(2f),
                circleStrokeColor(Color.WHITE),
            )
        )
        s.addLayer(labelLayer(LYR_AIRCRAFT_LABELS, SRC_AIRCRAFT))
    }

    private fun labelLayer(id: String, source: String) = SymbolLayer(id, source).withProperties(
        textField(get("label")),
        textFont(arrayOf("Noto Sans Bold")),
        textSize(12f),
        textColor(Color.WHITE),
        textAllowOverlap(true),
        textIgnorePlacement(true),
    )

    private fun onMapClick(point: LatLng): Boolean {
        val m = map ?: return false
        if (moveMode) {
            editor.moveSelected(point.latitude, point.longitude)
            moveMode = false
            refresh()
            return true
        }
        val p = m.projection.toScreenLocation(point)
        val r = TOUCH_RADIUS_DP * resources.displayMetrics.density
        val hit = m.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), LYR_WAYPOINTS).firstOrNull()
        when {
            hit != null -> editor.select(hit.getNumberProperty("idx").toInt())
            binding.btnAddMode.isChecked ->
                if (!editor.add(point.latitude, point.longitude)) toast(getString(R.string.planner_max_waypoints))
            else -> editor.select(null)
        }
        refresh()
        return true
    }

    /** Przerysowuje trase na mapie i odswieza panele. */
    private fun refresh() {
        val wps = editor.waypoints
        style?.let { s ->
            s.getSourceAs<GeoJsonSource>(SRC_WAYPOINTS)?.setGeoJson(
                FeatureCollection.fromFeatures(wps.mapIndexed { i, wp ->
                    Feature.fromGeometry(Point.fromLngLat(wp.lng, wp.lat)).apply {
                        addNumberProperty("idx", i)
                        addStringProperty("label", (i + 1).toString())
                        addBooleanProperty("selected", i == editor.selected)
                    }
                })
            )
            s.getSourceAs<GeoJsonSource>(SRC_ROUTE)?.setGeoJson(
                FeatureCollection.fromFeatures(
                    if (wps.size < 2) emptyList()
                    else listOf(Feature.fromGeometry(LineString.fromLngLats(wps.map { Point.fromLngLat(it.lng, it.lat) })))
                )
            )
        }
        binding.tvStats.text = statsText()
        updateWaypointPanel()
        binding.btnAddMode.setText(if (binding.btnAddMode.isChecked) R.string.planner_add_on else R.string.planner_add_off)
    }

    private fun statsText(): String {
        val m = editor.mission
        val s = m.stats()
        return buildString {
            appendLine("Misja:    ${m.name.ifBlank { "(bez nazwy)" }}")
            appendLine("Punkty:   ${s.waypointCount}")
            appendLine("Trasa:    ${formatDistance(s.distance)}")
            appendLine("Czas:     ${formatDuration(s.durationSec)}")
            appendLine("Maks. wys: ${s.maxAltitude.toInt()} / ${editor.maxAltitude.toInt()} m (limit)")
            append("Koniec:   ${finishLabel(m.finishAction)}")
            if (s.waypointCount == 0) append("\n\n${getString(R.string.planner_empty)}")
        }
    }

    private fun updateWaypointPanel() {
        val i = editor.selected
        val wp = editor.selectedWaypoint
        binding.panelWaypoint.visibility = if (wp != null) View.VISIBLE else View.GONE
        if (i == null || wp == null) return
        val leg = editor.waypoints.getOrNull(i - 1)?.let { prev ->
            " | odc. ${formatDistance(GeoMath.distance(prev.lat, prev.lng, wp.lat, wp.lng))}"
        } ?: ""
        binding.tvWaypoint.text = String.format(
            Locale.US, "#%d  %d m  %.0f m/s%s", i + 1, wp.altitude.toInt(), wp.speed, leg
        )
        binding.btnMove.alpha = if (moveMode) 0.5f else 1f
    }

    private fun updateDroneMarker(t: Telemetry?) {
        val src = style?.getSourceAs<GeoJsonSource>(SRC_AIRCRAFT) ?: return
        val features = mutableListOf<Feature>()
        if (t?.homeLat != null && t.homeLng != null && Telemetry.isValidCoord(t.homeLat, t.homeLng)) {
            features += marker(t.homeLat, t.homeLng, "home", "H")
        }
        if (t?.lat != null && t.lng != null && Telemetry.isValidCoord(t.lat, t.lng)) {
            features += marker(t.lat, t.lng, "drone", "D")
        }
        src.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    private fun marker(lat: Double, lng: Double, kind: String, label: String) =
        Feature.fromGeometry(Point.fromLngLat(lng, lat)).apply {
            addStringProperty("kind", kind)
            addStringProperty("label", label)
        }

    // ---------- Przyciski ----------

    private fun setupButtons() = with(binding) {
        btnAddMode.addOnCheckedChangeListener { _, _ ->
            moveMode = false
            refresh()
        }
        btnSatellite.setOnClickListener { setSatellite(!satellite) }
        btnMyLocation.setOnClickListener { centerOnMyLocation() }
        btnDrone.setOnClickListener { centerOnDrone() }
        btnFit.setOnClickListener { fitRoute() }
        btnSettings.setOnClickListener { showSettingsDialog() }
        btnSave.setOnClickListener { showSaveDialog() }
        btnLoad.setOnClickListener { showLoadDialog() }
        btnClear.setOnClickListener {
            if (editor.waypoints.isEmpty()) return@setOnClickListener
            AlertDialog.Builder(this@PlannerActivity)
                .setMessage(R.string.planner_clear_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ -> editor.clear(); moveMode = false; refresh() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        btnAltDown.setOnClickListener { editor.changeSelectedAltitude(-ALT_STEP); refresh() }
        btnAltUp.setOnClickListener { editor.changeSelectedAltitude(ALT_STEP); refresh() }
        btnSpeedDown.setOnClickListener { editor.changeSelectedSpeed(-SPEED_STEP); refresh() }
        btnSpeedUp.setOnClickListener { editor.changeSelectedSpeed(SPEED_STEP); refresh() }
        btnMove.setOnClickListener {
            moveMode = !moveMode
            if (moveMode) toast(getString(R.string.planner_move_hint))
            refresh()
        }
        btnDelete.setOnClickListener { editor.deleteSelected(); moveMode = false; refresh() }
    }

    private fun setSatellite(on: Boolean) {
        satellite = on
        style?.getLayer(LYR_SATELLITE)?.setProperties(visibility(if (on) Property.VISIBLE else Property.NONE))
        binding.btnSatellite.setText(if (on) R.string.planner_map else R.string.planner_satellite)
        binding.tvAttribution.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun centerOnMyLocation() {
        if (!hasLocationPermission()) {
            requestLocationPermission()
            return
        }
        enableLocation(centerOnFix = false)
        val loc = map?.locationComponent?.takeIf { it.isLocationComponentActivated }?.lastKnownLocation
        if (loc == null) toast(getString(R.string.planner_no_location))
        else map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(loc.latitude, loc.longitude), 17.0))
    }

    private fun centerOnDrone() {
        val t = TelemetryMonitor.live.value
        if (t?.lat == null || t.lng == null || !Telemetry.isValidCoord(t.lat, t.lng)) {
            toast(getString(R.string.planner_no_drone))
            return
        }
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(t.lat, t.lng), 17.0))
    }

    private fun fitRoute() {
        val wps = editor.waypoints
        when (wps.size) {
            0 -> toast(getString(R.string.planner_empty))
            1 -> map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(wps[0].lat, wps[0].lng), 17.0))
            else -> {
                val b = LatLngBounds.Builder().apply { wps.forEach { include(LatLng(it.lat, it.lng)) } }.build()
                map?.animateCamera(CameraUpdateFactory.newLatLngBounds(b, dp(80)))
            }
        }
    }

    // ---------- Dialogi ----------

    private fun showSettingsDialog() {
        val pad = dp(20)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        fun label(text: String) = TextView(this).apply { this.text = text }.also { content.addView(it) }
        fun numberField(value: Double) = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(value.toInt().toString())
        }.also { content.addView(it) }

        label(getString(R.string.planner_max_alt, MissionLimits.MIN_ALTITUDE.toInt(), MissionLimits.MAX_ALTITUDE.toInt()))
        val maxAlt = numberField(editor.maxAltitude)
        label(getString(R.string.planner_default_alt))
        val alt = numberField(editor.defaultAltitude)
        label(getString(R.string.planner_default_speed, MissionLimits.MIN_SPEED.toInt(), MissionLimits.MAX_SPEED.toInt()))
        val speed = numberField(editor.defaultSpeed)
        val applyAll = CheckBox(this).apply { setText(R.string.planner_apply_all) }.also { content.addView(it) }

        label(getString(R.string.planner_finish))
        val group = RadioGroup(this).also { content.addView(it) }
        val buttons = FinishAction.entries.associateWith { action ->
            RadioButton(this).apply {
                id = View.generateViewId()
                text = finishLabel(action)
            }.also { group.addView(it) }
        }
        group.check(buttons.getValue(editor.mission.finishAction).id)
        label(getString(R.string.planner_altitude_note)).setPadding(0, pad / 2, 0, 0)

        AlertDialog.Builder(this)
            .setTitle(R.string.planner_settings_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // Najpierw limit - wysokosc domyslna jest do niego przycinana.
                maxAlt.text.toString().replace(',', '.').toDoubleOrNull()?.let { reportLowered(editor.setMaxAltitude(it)) }
                alt.text.toString().replace(',', '.').toDoubleOrNull()?.let { editor.defaultAltitude = it }
                speed.text.toString().replace(',', '.').toDoubleOrNull()?.let { editor.defaultSpeed = it }
                if (applyAll.isChecked) editor.applyDefaultsToAll()
                buttons.entries.firstOrNull { it.value.id == group.checkedRadioButtonId }
                    ?.let { editor.setFinishAction(it.key) }
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSaveDialog() {
        if (editor.waypoints.isEmpty()) {
            toast(getString(R.string.planner_empty))
            return
        }
        val input = EditText(this).apply {
            setHint(R.string.planner_save_hint)
            setText(editor.mission.name)
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.planner_save_title)
            .setView(LinearLayout(this).apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                editor.rename(name)
                store.save(editor.mission)
                toast(getString(R.string.planner_saved, name))
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showLoadDialog() {
        val names = store.list()
        if (names.isEmpty()) {
            toast(getString(R.string.planner_no_saved))
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.planner_load_title)
            .setItems(names.toTypedArray()) { _, which ->
                try {
                    reportLowered(editor.load(store.load(names[which])))
                    moveMode = false
                    refresh()
                    fitRoute()
                } catch (e: Exception) {
                    toast(getString(R.string.planner_load_error, e.message ?: names[which]))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------- Lokalizacja telefonu ----------

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestLocationPermission() = locationPermission.launch(
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    )

    @SuppressLint("MissingPermission")
    private fun enableLocation(centerOnFix: Boolean) {
        val m = map ?: return
        val s = style ?: return
        if (!hasLocationPermission()) return
        val lc = m.locationComponent
        if (!lc.isLocationComponentActivated) {
            lc.activateLocationComponent(LocationComponentActivationOptions.builder(this, s).build())
        }
        lc.isLocationComponentEnabled = true
        lc.renderMode = RenderMode.COMPASS
        if (centerOnFix) lc.lastKnownLocation?.let {
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.latitude, it.longitude), 16.0))
        }
    }

    // ---------- Stan: szkic misji, ustawienia, kamera ----------

    private fun restoreState() {
        editor.setMaxAltitude(prefs.getFloat(PREF_MAX_ALT, MissionLimits.MAX_ALTITUDE.toFloat()).toDouble())
        runCatching { if (draftFile.exists()) editor.load(MissionJson.fromJson(draftFile.readText())) }
        editor.defaultAltitude = prefs.getFloat(PREF_ALT, MissionLimits.DEFAULT_ALTITUDE.toFloat()).toDouble()
        editor.defaultSpeed = prefs.getFloat(PREF_SPEED, MissionLimits.DEFAULT_SPEED.toFloat()).toDouble()
        setSatellite(prefs.getBoolean(PREF_SATELLITE, false))
    }

    private fun restoreCamera(m: MapLibreMap) {
        val target = if (prefs.contains(PREF_CAM_LAT))
            LatLng(prefs.getFloat(PREF_CAM_LAT, 0f).toDouble(), prefs.getFloat(PREF_CAM_LNG, 0f).toDouble())
        else POLAND_CENTER
        val zoom = prefs.getFloat(PREF_CAM_ZOOM, 5.5f).toDouble()
        m.cameraPosition = CameraPosition.Builder().target(target).zoom(zoom).build()
    }

    /** Szkic zapisywany przy kazdym wyjsciu z ekranu - niezapisana trasa nie ginie. */
    private fun saveState() {
        runCatching { draftFile.writeText(MissionJson.toJson(editor.mission)) }
        prefs.edit().apply {
            putFloat(PREF_MAX_ALT, editor.maxAltitude.toFloat())
            putFloat(PREF_ALT, editor.defaultAltitude.toFloat())
            putFloat(PREF_SPEED, editor.defaultSpeed.toFloat())
            putBoolean(PREF_SATELLITE, satellite)
            map?.cameraPosition?.let { cam ->
                cam.target?.let {
                    putFloat(PREF_CAM_LAT, it.latitude.toFloat())
                    putFloat(PREF_CAM_LNG, it.longitude.toFloat())
                    putFloat(PREF_CAM_ZOOM, cam.zoom.toFloat())
                }
            }
        }.apply()
    }

    // ---------- Pomocnicze ----------

    private fun finishLabel(a: FinishAction) = getString(
        when (a) {
            FinishAction.RETURN_HOME -> R.string.finish_return_home
            FinishAction.HOVER -> R.string.finish_hover
            FinishAction.LAND -> R.string.finish_land
        }
    )

    private fun formatDistance(m: Double) =
        if (m < 1000) "${m.toInt()} m" else String.format(Locale.US, "%.2f km", m / 1000)

    private fun formatDuration(sec: Double): String {
        val s = sec.toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Informuje, ze punkty trasy zostaly obnizone do limitu wysokosci. */
    private fun reportLowered(count: Int) {
        if (count > 0) toast(getString(R.string.planner_lowered, count, editor.maxAltitude.toInt()))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ---------- Cykl zycia MapView ----------

    override fun onStart() { super.onStart(); binding.mapView.onStart() }
    override fun onResume() { super.onResume(); binding.mapView.onResume() }
    override fun onPause() { saveState(); binding.mapView.onPause(); super.onPause() }
    override fun onStop() { binding.mapView.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); binding.mapView.onLowMemory() }
    override fun onDestroy() { binding.mapView.onDestroy(); super.onDestroy() }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.mapView.onSaveInstanceState(outState)
    }

    companion object {
        /** Darmowy styl wektorowy bez klucza API (https://openfreemap.org). */
        private const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
        private const val ESRI_URL =
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"

        private const val SRC_SATELLITE = "sat-src"
        private const val SRC_ROUTE = "route-src"
        private const val SRC_WAYPOINTS = "wp-src"
        private const val SRC_AIRCRAFT = "aircraft-src"
        private const val LYR_SATELLITE = "sat"
        private const val LYR_ROUTE = "route"
        private const val LYR_WAYPOINTS = "wp"
        private const val LYR_WAYPOINT_LABELS = "wp-labels"
        private const val LYR_AIRCRAFT = "aircraft"
        private const val LYR_AIRCRAFT_LABELS = "aircraft-labels"

        private val ROUTE_COLOR = Color.parseColor("#FFC107")
        private val WAYPOINT_COLOR = Color.parseColor("#1E88E5")
        private val SELECTED_COLOR = Color.parseColor("#E53935")
        private val DRONE_COLOR = Color.parseColor("#D81B60")
        private val HOME_COLOR = Color.parseColor("#43A047")

        private const val TOUCH_RADIUS_DP = 20
        private const val ALT_STEP = 5.0
        private const val SPEED_STEP = 1.0
        private val POLAND_CENTER = LatLng(52.0, 19.4)

        private const val PREF_MAX_ALT = "maxAltitude"
        private const val PREF_ALT = "defaultAltitude"
        private const val PREF_SPEED = "defaultSpeed"
        private const val PREF_SATELLITE = "satellite"
        private const val PREF_CAM_LAT = "camLat"
        private const val PREF_CAM_LNG = "camLng"
        private const val PREF_CAM_ZOOM = "camZoom"
    }
}
