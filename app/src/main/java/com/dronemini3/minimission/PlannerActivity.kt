package com.dronemini3.minimission

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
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
import com.dronemini3.minimission.mission.CameraSettings
import com.dronemini3.minimission.mission.CameraSpec
import com.dronemini3.minimission.mission.FinishAction
import com.dronemini3.minimission.mission.GeoMath
import com.dronemini3.minimission.mission.GeoPoint
import com.dronemini3.minimission.mission.MissionEditor
import com.dronemini3.minimission.mission.MissionJson
import com.dronemini3.minimission.mission.MissionLimits
import com.dronemini3.minimission.mission.MissionStore
import com.dronemini3.minimission.mission.SurveyError
import com.dronemini3.minimission.mission.SurveyParams
import com.dronemini3.minimission.mission.SurveyPlan
import com.dronemini3.minimission.mission.SurveyPlanner
import com.dronemini3.minimission.mission.WhiteBalance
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
import org.maplibre.android.style.expressions.Expression.coalesce
import org.maplibre.android.style.expressions.Expression.color
import org.maplibre.android.style.expressions.Expression.eq
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.switchCase
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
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
import org.maplibre.geojson.Polygon
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Planer trasy: mapa, punkty trasy, obszar do fotografowania, zapis/odczyt misji.
 * Logika edycji i generowania tras siedzi w pakiecie mission (testowana na JVM); tu jest mapa i UI.
 */
class PlannerActivity : AppCompatActivity() {

    /** Co robi stukniecie w mape. */
    private enum class Mode { NONE, POINTS, AREA }

    private lateinit var binding: ActivityPlannerBinding
    private lateinit var store: MissionStore
    private val editor = MissionEditor()

    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var mode = Mode.NONE
    private var moveMode = false
    private var satellite = false

    /** Wierzcholki obszaru w trakcie edycji (tryb AREA). */
    private val areaVertices = mutableListOf<GeoPoint>()
    private var surveyParams = SurveyParams()
    private var autoDirection = true
    private var cameraSettings = CameraSettings()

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
        binding.root.applySystemBarPadding()

        store = MissionStore(filesDir)
        restoreState()

        binding.mapView.onCreate(savedInstanceState)
        binding.mapView.getMapAsync { m ->
            map = m
            m.uiSettings.isRotateGesturesEnabled = false // polnoc zawsze u gory - prosciej przy planowaniu
            // Logo i atrybucja (wymagana licencja OSM) w prawym gornym rogu obok przyciskow,
            // zeby nie chowaly sie pod dolnym panelem.
            m.uiSettings.logoGravity = Gravity.TOP or Gravity.END
            m.uiSettings.setLogoMargins(0, dp(6), dp(140), 0)
            m.uiSettings.attributionGravity = Gravity.TOP or Gravity.END
            m.uiSettings.setAttributionMargins(0, dp(6), dp(104), 0)
            restoreCamera(m)
            m.setStyle(Style.Builder().fromUri(STYLE_URL)) { s ->
                style = s
                localizeLabels(s)
                setupLayers(s)
                m.addOnMapClickListener { onMapClick(it) }
                m.addOnMapLongClickListener { startSimulatorAt(it); true }
                refresh()
                updateDroneMarker(TelemetryMonitor.live.value)
                // Centruj na telefonie, dopoki uzytkownik nie przyblizyl mapy recznie (np. pierwszy start).
                if (hasLocationPermission()) enableLocation(centerOnFix = m.cameraPosition.zoom < 10)
                else requestLocationPermission()
            }
        }

        setupButtons()
        TelemetryMonitor.live.observe(this) { updateDroneMarker(it); updateFlightUi() }
        MissionRunner.status.observe(this) { updateFlightUi(it) }
        refresh()
    }

    // ---------- Mapa ----------

    private fun setupLayers(s: Style) {
        s.addSource(RasterSource(SRC_SATELLITE, TileSet("tileset", ESRI_URL), 256))
        s.addLayer(
            RasterLayer(LYR_SATELLITE, SRC_SATELLITE)
                .withProperties(visibility(if (satellite) Property.VISIBLE else Property.NONE))
        )

        listOf(SRC_AREA, SRC_AREA_VERTICES, SRC_ROUTE, SRC_WAYPOINTS, SRC_AIRCRAFT).forEach { s.addSource(GeoJsonSource(it)) }

        // Obszar: polprzezroczyste wypelnienie + przerywany obrys + narozniki.
        s.addLayer(FillLayer(LYR_AREA_FILL, SRC_AREA).withProperties(fillColor(AREA_COLOR), fillOpacity(0.2f)))
        s.addLayer(
            LineLayer(LYR_AREA_LINE, SRC_AREA)
                .withProperties(lineColor(AREA_COLOR), lineWidth(2f), lineDasharray(arrayOf(2f, 2f)))
        )
        s.addLayer(
            CircleLayer(LYR_AREA_VERTICES, SRC_AREA_VERTICES).withProperties(
                circleRadius(6f), circleColor(AREA_COLOR), circleStrokeWidth(1.5f), circleStrokeColor(Color.WHITE),
            )
        )

        // Trasa: odcinki ze zdjeciami na zielono, przeloty na zolto.
        s.addLayer(
            LineLayer(LYR_ROUTE, SRC_ROUTE).withProperties(
                lineColor(switchCase(eq(get("photo"), literal(true)), color(PHOTO_LEG_COLOR), color(ROUTE_COLOR))),
                lineWidth(2.5f),
            )
        )
        s.addLayer(
            CircleLayer(LYR_WAYPOINTS, SRC_WAYPOINTS).withProperties(
                circleRadius(9f),
                circleColor(switchCase(eq(get("selected"), literal(true)), color(SELECTED_COLOR), color(WAYPOINT_COLOR))),
                circleStrokeWidth(1.5f),
                circleStrokeColor(Color.WHITE),
            )
        )
        s.addLayer(labelLayer(LYR_WAYPOINT_LABELS, SRC_WAYPOINTS))

        s.addLayer(
            CircleLayer(LYR_AIRCRAFT, SRC_AIRCRAFT).withProperties(
                circleRadius(9f),
                circleColor(switchCase(eq(get("kind"), literal("drone")), color(DRONE_COLOR), color(HOME_COLOR))),
                circleStrokeWidth(1.5f),
                circleStrokeColor(Color.WHITE),
            ).withFilter(eq(get("kind"), literal("home")))
        )
        s.addLayer(labelLayer(LYR_AIRCRAFT_LABELS, SRC_AIRCRAFT).withFilter(eq(get("kind"), literal("home"))))
        // Dron osobno i jako ostatni - po powrocie stoi dokladnie na punkcie startu i nie moze sie pod nim schowac.
        s.addLayer(
            CircleLayer(LYR_DRONE, SRC_AIRCRAFT).withProperties(
                circleRadius(11f),
                circleColor(DRONE_COLOR),
                circleStrokeWidth(2f),
                circleStrokeColor(Color.WHITE),
            ).withFilter(eq(get("kind"), literal("drone")))
        )
        s.addLayer(labelLayer(LYR_DRONE_LABEL, SRC_AIRCRAFT).withFilter(eq(get("kind"), literal("drone"))))
    }

    /** Nazwy miejsc po polsku (name:pl), a gdy brak - nazwa lokalna. Numery drog zostaja bez zmian. */
    private fun localizeLabels(s: Style) {
        s.layers.filterIsInstance<SymbolLayer>()
            .filter { it.textField.expression?.toString()?.contains("name:latin") == true }
            .forEach { it.setProperties(textField(coalesce(get("name:pl"), get("name"), get("name:latin")))) }
    }

    private fun labelLayer(id: String, source: String) = SymbolLayer(id, source).withProperties(
        textField(get("label")),
        textFont(arrayOf("Noto Sans Bold")),
        textSize(10f),
        textColor(Color.WHITE),
        textAllowOverlap(true),
        textIgnorePlacement(true),
    )

    private fun onMapClick(point: LatLng): Boolean {
        val m = map ?: return false
        if (MissionRunner.status.value?.isActive == true) return true // w trakcie lotu mapa tylko do podgladu
        if (mode == Mode.AREA) {
            areaVertices += GeoPoint(point.latitude, point.longitude)
            refresh()
            return true
        }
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
            mode == Mode.POINTS ->
                if (!editor.add(point.latitude, point.longitude)) toast(getString(R.string.planner_max_waypoints))
            else -> editor.select(null)
        }
        refresh()
        return true
    }

    /** Przerysowuje mape i odswieza panele. */
    private fun refresh() {
        style?.let { s ->
            drawRoute(s)
            drawArea(s)
        }
        binding.tvStats.text = statsText()
        updateBottomPanel()
        saveDraft()
        binding.btnAddMode.backgroundTintList = ColorStateList.valueOf(if (mode == Mode.POINTS) ACTIVE_COLOR else IDLE_COLOR)
        binding.btnAreaMode.backgroundTintList = ColorStateList.valueOf(if (mode == Mode.AREA) AREA_ACTIVE_COLOR else IDLE_COLOR)
    }

    private fun drawRoute(s: Style) {
        val wps = editor.waypoints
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
            FeatureCollection.fromFeatures(wps.zipWithNext { a, b ->
                Feature.fromGeometry(
                    LineString.fromLngLats(listOf(Point.fromLngLat(a.lng, a.lat), Point.fromLngLat(b.lng, b.lat)))
                ).apply { addBooleanProperty("photo", b.photoIntervalM != null || b.photoIntervalSec != null) }
            })
        )
    }

    /** W trybie obszaru rysuje edytowane wierzcholki, poza nim - obszar zapisany w misji. */
    private fun drawArea(s: Style) {
        val polygon = if (mode == Mode.AREA) areaVertices else editor.mission.survey?.polygon.orEmpty()
        val ring = polygon.map { Point.fromLngLat(it.lng, it.lat) }
        s.getSourceAs<GeoJsonSource>(SRC_AREA)?.setGeoJson(
            FeatureCollection.fromFeatures(
                when {
                    ring.size >= 3 -> listOf(Feature.fromGeometry(Polygon.fromLngLats(listOf(ring + ring.first()))))
                    ring.size == 2 -> listOf(Feature.fromGeometry(LineString.fromLngLats(ring)))
                    else -> emptyList()
                }
            )
        )
        s.getSourceAs<GeoJsonSource>(SRC_AREA_VERTICES)?.setGeoJson(
            FeatureCollection.fromFeatures(
                if (mode == Mode.AREA) ring.map { Feature.fromGeometry(it) } else emptyList()
            )
        )
    }

    /** Kompaktowe podsumowanie: 2 linie + podpowiedz, gdy pusto. */
    private fun statsText(): String {
        val m = editor.mission
        val s = m.stats()
        return buildString {
            if (m.name.isNotBlank()) appendLine(m.name)
            append("${s.waypointCount} pkt · ${formatDistance(s.distance)} · ${formatDuration(s.durationSec)}")
            if (s.photoCount > 0) append(" · ${s.photoCount} zdj.")
            append("\nmaks. ${s.maxAltitude.toInt()}/${editor.maxAltitude.toInt()} m · ${finishShort(m.finishAction)}")
            when {
                mode == Mode.AREA -> append("\n${getString(R.string.planner_area_hint)}")
                s.waypointCount == 0 -> append("\n${getString(R.string.planner_empty)}")
            }
        }
    }

    private fun updateBottomPanel() {
        val wp = editor.selectedWaypoint
        val i = editor.selected
        val showArea = mode == Mode.AREA
        val showWaypoint = !showArea && wp != null && i != null
        binding.panelBottom.visibility = if (showArea || showWaypoint) View.VISIBLE else View.GONE
        binding.areaButtons.visibility = if (showArea) View.VISIBLE else View.GONE
        binding.waypointButtons.visibility = if (showWaypoint) View.VISIBLE else View.GONE

        if (showArea) {
            val ha = SurveyPlanner.area(areaVertices) / 10_000
            val p = surveyParams
            binding.tvPanel.text = String.format(
                Locale.US, "Obszar: %d pkt · %.2f ha\npokrycie %d/%d %% · %.0f m · kam. %.0f°",
                areaVertices.size, ha, (p.frontOverlap * 100).roundToInt(), (p.sideOverlap * 100).roundToInt(),
                p.altitude, p.gimbalPitch,
            )
        } else if (showWaypoint) {
            val leg = editor.waypoints.getOrNull(i!! - 1)?.let { prev ->
                "\nodc. ${formatDistance(GeoMath.distance(prev.lat, prev.lng, wp!!.lat, wp.lng))}"
            } ?: ""
            val gimbal = wp!!.gimbalPitch?.let { "${it.roundToInt()}°" } ?: "—"
            val photo = (wp.photoIntervalM?.let { " · zdj./${it.roundToInt()} m" } ?: "") +
                (wp.photoIntervalSec?.let { " · zdj./${it.roundToInt()} s" } ?: "") +
                (if (wp.photoAtWaypoint) " · zdj. w pkt" else "")
            binding.tvPanel.text = String.format(
                Locale.US, "#%d  %d m · %.0f m/s · kam. %s%s%s",
                i + 1, wp.altitude.toInt(), wp.speed, gimbal, photo, leg,
            )
            binding.btnMove.alpha = if (moveMode) 0.5f else 1f
        }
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
        btnAddMode.setOnClickListener { setMode(if (mode == Mode.POINTS) Mode.NONE else Mode.POINTS) }
        btnAreaMode.setOnClickListener { setMode(if (mode == Mode.AREA) Mode.NONE else Mode.AREA) }
        btnSatellite.setOnClickListener { setSatellite(!satellite) }
        btnMyLocation.setOnClickListener { centerOnMyLocation() }
        btnDrone.setOnClickListener { centerOnDrone() }
        btnFit.setOnClickListener { fitRoute() }
        btnSettings.setOnClickListener { showSettingsDialog() }
        btnSave.setOnClickListener { showSaveDialog() }
        btnLoad.setOnClickListener { showLoadDialog() }
        btnClear.setOnClickListener {
            if (editor.waypoints.isEmpty() && editor.mission.survey == null) return@setOnClickListener
            confirm(R.string.planner_clear_confirm) { editor.clear(); moveMode = false; refresh() }
        }

        btnAltDown.setOnClickListener { editor.changeSelectedAltitude(-ALT_STEP); refresh() }
        btnAltUp.setOnClickListener { editor.changeSelectedAltitude(ALT_STEP); refresh() }
        btnSpeedDown.setOnClickListener { editor.changeSelectedSpeed(-SPEED_STEP); refresh() }
        btnSpeedUp.setOnClickListener { editor.changeSelectedSpeed(SPEED_STEP); refresh() }
        btnGimbalDown.setOnClickListener { editor.changeSelectedGimbal(-GIMBAL_STEP); refresh() }
        btnGimbalUp.setOnClickListener { editor.changeSelectedGimbal(GIMBAL_STEP); refresh() }
        btnMove.setOnClickListener {
            moveMode = !moveMode
            if (moveMode) toast(getString(R.string.planner_move_hint))
            refresh()
        }
        btnDelete.setOnClickListener { editor.deleteSelected(); moveMode = false; refresh() }

        btnPhotos.setOnClickListener { showPhotosDialog() }
        btnFly.setOnClickListener { showPreflight() }
        btnFlightStop.setOnClickListener { MissionRunner.stop() }
        btnFlightRth.setOnClickListener { onFlightRthClick() }
        // Ten sam przycisk: potwierdzenie przy ochronie ladowania albo "laduj tutaj", gdy dron wisi.
        btnFlightLand.setOnClickListener {
            if (TelemetryMonitor.latest().landingConfirmationNeeded == true) MissionRunner.confirmLanding()
            else MissionRunner.landHere()
        }

        btnAreaUndo.setOnClickListener { areaVertices.removeLastOrNull(); refresh() }
        btnAreaParams.setOnClickListener { showSurveyParamsDialog() }
        btnAreaGenerate.setOnClickListener { generateSurvey() }
        btnAreaClear.setOnClickListener { areaVertices.clear(); refresh() }
    }

    private fun setMode(newMode: Mode) {
        // Wejscie w tryb obszaru: edytujemy obszar zapisany w misji (jesli jest).
        if (newMode == Mode.AREA && mode != Mode.AREA) {
            areaVertices.clear()
            editor.mission.survey?.let {
                areaVertices += it.polygon
                surveyParams = it.params
            }
            editor.select(null)
        }
        mode = newMode
        moveMode = false
        refresh()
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
        val points = editor.waypoints.map { LatLng(it.lat, it.lng) } +
            (if (mode == Mode.AREA) areaVertices else editor.mission.survey?.polygon.orEmpty()).map { LatLng(it.lat, it.lng) }
        when (points.size) {
            0 -> toast(getString(R.string.planner_empty))
            1 -> map?.animateCamera(CameraUpdateFactory.newLatLngZoom(points[0], 17.0))
            else -> {
                val b = LatLngBounds.Builder().apply { points.forEach { include(it) } }.build()
                map?.animateCamera(CameraUpdateFactory.newLatLngBounds(b, dp(60)))
            }
        }
    }

    /** Zdjecia na odcinku do zaznaczonego punktu: brak / co X m / co X s, plus zdjecie w punkcie. */
    private fun showPhotosDialog() {
        val i = editor.selected ?: return
        val wp = editor.selectedWaypoint ?: return
        val form = Form()
        val group = RadioGroup(this).also { form.add(it) }
        fun radio(textRes: Int) = RadioButton(this).apply {
            id = View.generateViewId()
            setText(textRes)
        }.also { group.addView(it) }
        val none = radio(R.string.planner_photos_none)
        val byDistance = radio(R.string.planner_photos_distance)
        val byTime = radio(R.string.planner_photos_time)
        val value = form.number(getString(R.string.planner_photos_value), wp.photoIntervalM ?: wp.photoIntervalSec ?: 10.0)
        group.check(
            when {
                wp.photoIntervalM != null -> byDistance.id
                wp.photoIntervalSec != null -> byTime.id
                else -> none.id
            }
        )
        val atWaypoint = form.check(getString(R.string.planner_photos_at_wp), wp.photoAtWaypoint)

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.planner_photos_title, i + 1))
            .setView(form.view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val x = value.number()?.takeIf { it > 0 }
                val minSec = CameraSpec.MINI_3.minPhotoIntervalSec
                editor.setSelectedPhotos(
                    intervalM = if (group.checkedRadioButtonId == byDistance.id) x else null,
                    intervalSec = if (group.checkedRadioButtonId == byTime.id) x?.coerceAtLeast(minSec) else null,
                    atWaypoint = atWaypoint.isChecked,
                )
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------- Lot ----------

    private fun showPreflight() {
        if (MissionRunner.status.value?.isActive == true) return
        val simulator = runCatching { SimulatorControl.isEnabled() }.getOrDefault(false)
        val result = Preflight.check(
            mission = editor.mission,
            maxAltitude = editor.maxAltitude,
            telemetry = TelemetryMonitor.latest(),
            telemetryAgeMs = SystemClock.elapsedRealtime() - TelemetryMonitor.lastUpdateMs,
            aircraftConnected = ConnectionState.aircraftConnected.value == true,
            axes = MissionRunner.axes,
            simulator = simulator,
            health = AircraftHealth.refresh(),
        )
        val s = editor.mission.stats()
        val message = buildString {
            appendLine(if (simulator) "Tryb: SYMULATOR" else "Tryb: LOT RZECZYWISTY")
            appendLine("${s.waypointCount} pkt · ${formatDistance(s.distance)} · ok. ${formatDuration(s.durationSec)} · maks. ${s.maxAltitude.toInt()} m")
            if (s.photoCount > 0) appendLine("Zdjęć: ok. ${s.photoCount}")
            appendLine("Na koniec: ${finishLabel(editor.mission.finishAction)}")
            if (result.errors.isNotEmpty()) {
                appendLine()
                result.errors.forEach { appendLine("✗ $it") }
            }
            if (result.warnings.isNotEmpty()) {
                appendLine()
                result.warnings.forEach { appendLine("⚠ $it") }
            }
            appendLine()
            append(getString(R.string.flight_safety))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.flight_preflight_title)
            .setMessage(message)
            .apply {
                if (result.canStart) setPositiveButton(R.string.flight_go) { _, _ ->
                    setMode(Mode.NONE)
                    editor.select(null)
                    MissionRunner.start(editor.mission, cameraSettings)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Przytrzymanie palca na mapie: symulator DJI w tym miejscu (zeby testowac misje tam, gdzie je zaplanowano). */
    private fun startSimulatorAt(point: LatLng) {
        if (MissionRunner.status.value?.isActive == true) return
        if (ConnectionState.aircraftConnected.value != true) {
            toast(getString(R.string.sim_needs_drone))
            return
        }
        if (runCatching { SimulatorControl.isEnabled() }.getOrDefault(false)) {
            toast(getString(R.string.sim_already_on))
            return
        }
        AlertDialog.Builder(this)
            .setMessage(R.string.sim_here_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                SimulatorControl.start(point.latitude to point.longitude)
                toast(getString(R.string.sim_header))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** W trakcie lotu: panel ze statusem + STOP/RTH, edycja ukryta. Po locie zostaje wynik i RTH. */
    /**
     * Panel lotu wg stanu misji i drona. Po misji sledzi powrot/ladowanie DJI:
     * odleglosc przy RTH, przycisk potwierdzenia ladowania, "na ziemi" po wyladowaniu.
     * Wolane przy zmianie statusu misji i przy kazdej telemetrii.
     */
    private fun updateFlightUi(s: MissionRunner.Status? = MissionRunner.status.value) {
        if (s == null) return
        val t = TelemetryMonitor.latest()
        val active = s.isActive
        val flying = t.isFlying == true
        val afterMission = !active && s.state != MissionRunner.State.IDLE && s.text.isNotEmpty()
        val returning = t.goHomeState == "RETURNING_TO_HOME"
        val landing = t.goHomeState == "LANDING"
        val needsConfirm = t.landingConfirmationNeeded == true

        // Panel tez wtedy, gdy dron jest w powietrzu bez komunikatu (np. po RTH z aplikacji).
        binding.panelFlight.visibility = if (active || afterMission || flying) View.VISIBLE else View.GONE
        binding.btnFlightStop.visibility = if (active) View.VISIBLE else View.GONE
        val hovering = !active && flying && !returning && !landing && !needsConfirm
        binding.btnFlightLand.visibility = if (needsConfirm || hovering) View.VISIBLE else View.GONE
        binding.btnFlightLand.setText(if (needsConfirm) R.string.flight_confirm_landing else R.string.flight_land_here)
        // RTH tylko w powietrzu; w trakcie powrotu ten sam przycisk go przerywa.
        binding.btnFlightRth.visibility = if (flying && !needsConfirm) View.VISIBLE else View.GONE
        binding.btnFlightRth.setText(
            when {
                returning -> R.string.flight_cancel_rth
                landing -> R.string.flight_cancel_landing
                else -> R.string.flight_rth
            }
        )

        val alt = (t.altitude ?: 0.0).roundToInt()
        val main = when {
            active -> s.text
            needsConfirm -> getString(R.string.flight_landing_needed)
            returning -> getString(R.string.flight_returning, (t.distanceToHome ?: 0.0).roundToInt(), alt)
            landing -> getString(R.string.flight_landing, alt)
            // Na ziemi: wynik misji (DONE) + "na ziemi"; po STOP/przerwaniu samo "na ziemi" (bez starych komunikatow).
            // Na ziemi: zawsze ostatni komunikat (np. powod odrzuconego startu) + "na ziemi".
            // Statycznych tekstow typu "Powrot do startu…" juz nie ma (returnHome nie ustawia tekstu).
            !flying && afterMission -> "${s.text}\n${getString(R.string.flight_landed)}"
            // Po STOP / przerwaniu: rzeczywisty stan zamiast ostatniego komunikatu
            // (np. "Powrot do startu…", gdy DJI przyjal RTH, ale go nie wykonal).
            hovering -> getString(R.string.flight_hovering, alt, (t.distanceToHome ?: 0.0).roundToInt())
            else -> s.text
        }
        val photos = if (s.photosOk + s.photosFailed > 0) {
            "\nZdjęcia: ${s.photosOk}" + if (s.photosFailed > 0) " (błędy: ${s.photosFailed})" else ""
        } else ""
        // Ostatni blad akcji tylko gdy dron jest jeszcze w powietrzu (na ziemi juz nieistotny).
        val notice = if (flying && s.notice.isNotEmpty()) "\n${s.notice}" else ""
        binding.tvFlight.text = main + notice + photos

        // Przelaczenie edycji tylko przy zmianie aktywnosci (refresh zapisuje szkic - nie przy kazdej telemetrii).
        if (active != flightUiActive) {
            flightUiActive = active
            binding.sideColumn.visibility = if (active) View.GONE else View.VISIBLE
            if (active) binding.panelBottom.visibility = View.GONE else refresh()
        }
    }

    private var flightUiActive = false

    private fun onFlightRthClick() {
        val state = TelemetryMonitor.latest().goHomeState
        when (state) {
            "RETURNING_TO_HOME" -> MissionRunner.cancelReturnHome()
            // Ladowanie (automatyczne albo koncowka RTH) przerywa sie inna komenda niz powrot.
            "LANDING" -> MissionRunner.cancelLanding()
            else -> MissionRunner.returnHome()
        }
    }

    // ---------- Obszar: parametry i generowanie ----------

    private fun showSurveyParamsDialog() {
        val form = Form()
        val p = surveyParams
        val alt = form.number(getString(R.string.planner_area_altitude), p.altitude)
        val speed = form.number(getString(R.string.planner_area_speed), p.speed)
        val pitch = form.number(getString(R.string.planner_area_pitch), p.gimbalPitch, signed = true)
        val front = form.number(getString(R.string.planner_area_front), p.frontOverlap * 100)
        val side = form.number(getString(R.string.planner_area_side), p.sideOverlap * 100)
        val auto = form.check(getString(R.string.planner_area_auto_dir), autoDirection)
        val dir = form.number(getString(R.string.planner_area_direction), p.directionDeg)
        val cross = form.check(getString(R.string.planner_area_cross), p.crossGrid)
        form.note(getString(R.string.planner_area_tips))

        dir.isEnabled = !auto.isChecked
        auto.setOnCheckedChangeListener { _, on -> dir.isEnabled = !on }

        AlertDialog.Builder(this)
            .setTitle(R.string.planner_area_title)
            .setView(form.view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                autoDirection = auto.isChecked
                surveyParams = SurveyParams(
                    altitude = alt.number() ?: p.altitude,
                    speed = speed.number() ?: p.speed,
                    gimbalPitch = (pitch.number() ?: p.gimbalPitch)
                        .coerceIn(MissionLimits.MIN_GIMBAL_PITCH, SurveyParams.MAX_SURVEY_PITCH),
                    frontOverlap = ((front.number() ?: (p.frontOverlap * 100)) / 100)
                        .coerceIn(SurveyParams.MIN_OVERLAP, SurveyParams.MAX_OVERLAP),
                    sideOverlap = ((side.number() ?: (p.sideOverlap * 100)) / 100)
                        .coerceIn(SurveyParams.MIN_OVERLAP, SurveyParams.MAX_OVERLAP),
                    directionDeg = ((dir.number() ?: p.directionDeg) % 180 + 180) % 180,
                    crossGrid = cross.isChecked,
                )
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun generateSurvey() {
        if (areaVertices.size < 3) {
            toast(getString(R.string.planner_area_hint))
            return
        }
        val hasManualRoute = editor.waypoints.isNotEmpty() && editor.mission.survey == null
        if (hasManualRoute) confirm(R.string.planner_area_replace) { doGenerateSurvey() } else doGenerateSurvey()
    }

    private fun doGenerateSurvey() {
        val params = if (autoDirection)
            surveyParams.copy(directionDeg = SurveyPlanner.longestEdgeDirection(areaVertices))
        else surveyParams
        val result = try {
            SurveyPlanner.generate(areaVertices, params, editor.maxAltitude, cameraSettings.maxPhotoSpeed)
        } catch (e: SurveyError) {
            toast(e.message ?: "")
            return
        }
        surveyParams = params
        editor.applySurvey(SurveyPlan(areaVertices.toList(), params), result.waypoints)
        mode = Mode.NONE
        refresh()
        fitRoute()

        val s = editor.mission.stats()
        val summary = buildString {
            appendLine(String.format(Locale.US, "Obszar: %.2f ha", result.areaM2 / 10_000))
            appendLine("Linie: ${result.lineCount} · kierunek ${params.directionDeg.roundToInt()}°" +
                if (params.crossGrid) " + ${(params.directionDeg + 90).roundToInt() % 180}°" else "")
            appendLine(String.format(Locale.US, "Wysokość: %.0f m · kamera %.0f°", result.altitude, params.gimbalPitch))
            appendLine(String.format(Locale.US, "Rozdzielczość: ok. %.1f cm/px", result.gsdCm))
            appendLine(String.format(Locale.US, "Rozstaw linii: %.1f m · zdjęcie co %.1f m", result.lineSpacing, result.photoSpacing))
            appendLine("Zdjęć: ok. ${s.photoCount}")
            appendLine("Trasa: ${formatDistance(s.distance)} · czas ok. ${formatDuration(s.durationSec)}")
            if (result.speedLimited) {
                append("\n" + getString(R.string.planner_area_speed_limited, result.speed, CameraSpec.MINI_3.minPhotoIntervalSec))
            }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.planner_area_result_title)
            .setMessage(summary)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ---------- Dialogi misji ----------

    private fun showSettingsDialog() {
        val form = Form()
        val maxAlt = form.number(
            getString(R.string.planner_max_alt, MissionLimits.MIN_ALTITUDE.toInt(), MissionLimits.MAX_ALTITUDE.toInt()),
            editor.maxAltitude,
        )
        val alt = form.number(getString(R.string.planner_default_alt), editor.defaultAltitude)
        val speed = form.number(
            getString(R.string.planner_default_speed, MissionLimits.MIN_SPEED.toInt(), MissionLimits.MAX_SPEED.toInt()),
            editor.defaultSpeed,
        )
        val applyAll = form.check(getString(R.string.planner_apply_all), false)
        form.note(getString(R.string.planner_finish))
        val group = RadioGroup(this).also { form.add(it) }
        val buttons = FinishAction.entries.associateWith { action ->
            RadioButton(this).apply {
                id = View.generateViewId()
                text = finishLabel(action)
            }.also { group.addView(it) }
        }
        group.check(buttons.getValue(editor.mission.finishAction).id)
        form.note(getString(R.string.planner_altitude_note))

        // Aparat podczas misji (ustawienie aplikacji).
        form.note(getString(R.string.camera_section))
        val photoSpeed = form.number(
            getString(R.string.camera_max_speed, CameraSettings.RECOMMENDED_MAX_PHOTO_SPEED.toInt()), cameraSettings.maxPhotoSpeed,
        )
        form.note(getString(R.string.camera_wb))
        val wbGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }.also { form.add(it) }
        val wbButtons = WhiteBalance.entries.associateWith { wb ->
            RadioButton(this).apply {
                id = View.generateViewId()
                setText(
                    when (wb) {
                        WhiteBalance.AUTO -> R.string.camera_wb_auto
                        WhiteBalance.SUNNY -> R.string.camera_wb_sunny
                        WhiteBalance.CLOUDY -> R.string.camera_wb_cloudy
                    }
                )
            }.also { wbGroup.addView(it) }
        }
        wbGroup.check(wbButtons.getValue(cameraSettings.whiteBalance).id)
        val lockAe = form.check(getString(R.string.camera_lock_exposure), cameraSettings.lockExposure)

        AlertDialog.Builder(this)
            .setTitle(R.string.planner_settings_title)
            .setView(form.view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // Najpierw limit - wysokosc domyslna jest do niego przycinana.
                maxAlt.number()?.let { reportLowered(editor.setMaxAltitude(it)) }
                alt.number()?.let { editor.defaultAltitude = it }
                speed.number()?.let { editor.defaultSpeed = it }
                if (applyAll.isChecked) editor.applyDefaultsToAll()
                cameraSettings = CameraSettings(
                    maxPhotoSpeed = CameraSettings.clampSpeed(photoSpeed.number() ?: cameraSettings.maxPhotoSpeed),
                    whiteBalance = wbButtons.entries.firstOrNull { it.value.id == wbGroup.checkedRadioButtonId }?.key
                        ?: cameraSettings.whiteBalance,
                    lockExposure = lockAe.isChecked,
                )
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
        val form = Form()
        val input = EditText(this).apply {
            setHint(R.string.planner_save_hint)
            setText(editor.mission.name)
            setSingleLine()
        }.also { form.add(it) }
        AlertDialog.Builder(this)
            .setTitle(R.string.planner_save_title)
            .setView(form.view)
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
                    mode = Mode.NONE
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

    private fun confirm(messageRes: Int, onOk: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(messageRes)
            .setPositiveButton(android.R.string.ok) { _, _ -> onOk() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Prosty formularz do dialogow: etykieta + pole liczbowe / checkbox / notka. */
    private inner class Form {
        private val content = LinearLayout(this@PlannerActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val view = ScrollView(this@PlannerActivity).apply { addView(content) }

        fun add(v: View) = content.addView(v)

        fun number(label: String, value: Double, signed: Boolean = false): EditText {
            note(label)
            return EditText(this@PlannerActivity).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                    (if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
                setText(if (value % 1.0 == 0.0) value.toInt().toString() else String.format(Locale.US, "%.1f", value))
                textSize = 14f
            }.also { add(it) }
        }

        fun check(label: String, checked: Boolean) = CheckBox(this@PlannerActivity).apply {
            text = label
            isChecked = checked
            textSize = 13f
        }.also { add(it) }

        fun note(text: String) = TextView(this@PlannerActivity).apply {
            this.text = text
            textSize = 12f
            setPadding(0, dp(6), 0, 0)
        }.also { add(it) }
    }

    private fun EditText.number(): Double? = text.toString().replace(',', '.').toDoubleOrNull()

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
        editor.mission.survey?.let { surveyParams = it.params }
        setSatellite(prefs.getBoolean(PREF_SATELLITE, false))
        cameraSettings = CameraSettings(
            maxPhotoSpeed = prefs.getFloat(PREF_CAM_SPEED, CameraSettings.DEFAULT_MAX_PHOTO_SPEED.toFloat()).toDouble(),
            whiteBalance = runCatching { WhiteBalance.valueOf(prefs.getString(PREF_CAM_WB, null)!!) }.getOrDefault(WhiteBalance.AUTO),
            lockExposure = prefs.getBoolean(PREF_CAM_AE_LOCK, false),
        )
    }

    private fun restoreCamera(m: MapLibreMap) {
        val target = if (prefs.contains(PREF_CAM_LAT))
            LatLng(prefs.getFloat(PREF_CAM_LAT, 0f).toDouble(), prefs.getFloat(PREF_CAM_LNG, 0f).toDouble())
        else POLAND_CENTER
        val zoom = prefs.getFloat(PREF_CAM_ZOOM, 5.5f).toDouble()
        m.cameraPosition = CameraPosition.Builder().target(target).zoom(zoom).build()
    }

    /**
     * Szkic zapisywany po kazdej zmianie (wolane z [refresh]) - przetrwa tez zabicie procesu
     * bez onPause (awaria, reinstalacja, system). Plik ma ulamek KB, wiec zapis nic nie kosztuje.
     */
    private fun saveDraft() {
        runCatching { draftFile.writeText(MissionJson.toJson(editor.mission)) }
    }

    private fun saveState() {
        saveDraft()
        prefs.edit().apply {
            putFloat(PREF_MAX_ALT, editor.maxAltitude.toFloat())
            putFloat(PREF_ALT, editor.defaultAltitude.toFloat())
            putFloat(PREF_SPEED, editor.defaultSpeed.toFloat())
            putBoolean(PREF_SATELLITE, satellite)
            putFloat(PREF_CAM_SPEED, cameraSettings.maxPhotoSpeed.toFloat())
            putString(PREF_CAM_WB, cameraSettings.whiteBalance.name)
            putBoolean(PREF_CAM_AE_LOCK, cameraSettings.lockExposure)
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

    private fun finishShort(a: FinishAction) = when (a) {
        FinishAction.RETURN_HOME -> "RTH"
        FinishAction.HOVER -> "zawis"
        FinishAction.LAND -> "lądow."
    }

    private fun formatDistance(m: Double) =
        if (m < 1000) "${m.toInt()} m" else String.format(Locale.US, "%.2f km", m / 1000)

    private fun formatDuration(sec: Double): String {
        val s = sec.toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    /** Informuje, ze punkty trasy zostaly obnizone do limitu wysokosci. */
    private fun reportLowered(count: Int) {
        if (count > 0) toast(getString(R.string.planner_lowered, count, editor.maxAltitude.toInt()))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ---------- Cykl zycia MapView ----------

    override fun onStart() { super.onStart(); binding.mapView.onStart() }
    override fun onResume() { super.onResume(); binding.mapView.onResume() }
    override fun onPause() { saveState(); binding.mapView.onPause(); super.onPause() }
    override fun onStop() {
        // Aplikacja zniknela z ekranu w trakcie lotu (inna aplikacja, przycisk Home) -> uzytkownik
        // nie widzi przycisku STOP, wiec zatrzymujemy misje: dron wisi, steruje pilot.
        if (!isChangingConfigurations && MissionRunner.status.value?.isActive == true) {
            MissionRunner.stop(getString(R.string.flight_stopped_background))
        }
        binding.mapView.onStop()
        super.onStop()
    }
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
        private const val SRC_AREA = "area-src"
        private const val SRC_AREA_VERTICES = "area-vertices-src"
        private const val SRC_ROUTE = "route-src"
        private const val SRC_WAYPOINTS = "wp-src"
        private const val SRC_AIRCRAFT = "aircraft-src"
        private const val LYR_SATELLITE = "sat"
        private const val LYR_AREA_FILL = "area-fill"
        private const val LYR_AREA_LINE = "area-line"
        private const val LYR_AREA_VERTICES = "area-vertices"
        private const val LYR_ROUTE = "route"
        private const val LYR_WAYPOINTS = "wp"
        private const val LYR_WAYPOINT_LABELS = "wp-labels"
        private const val LYR_AIRCRAFT = "aircraft"
        private const val LYR_AIRCRAFT_LABELS = "aircraft-labels"
        private const val LYR_DRONE = "drone"
        private const val LYR_DRONE_LABEL = "drone-label"

        private val ROUTE_COLOR = Color.parseColor("#FFC107")
        private val PHOTO_LEG_COLOR = Color.parseColor("#00E676")
        private val AREA_COLOR = Color.parseColor("#FF6D00")
        private val WAYPOINT_COLOR = Color.parseColor("#1E88E5")
        private val SELECTED_COLOR = Color.parseColor("#E53935")
        private val DRONE_COLOR = Color.parseColor("#D81B60")
        private val HOME_COLOR = Color.parseColor("#43A047")
        private val ACTIVE_COLOR = Color.parseColor("#2E7D32")
        private val AREA_ACTIVE_COLOR = Color.parseColor("#E65100")
        private val IDLE_COLOR = Color.parseColor("#CC263238")

        private const val TOUCH_RADIUS_DP = 20
        private const val ALT_STEP = 5.0
        private const val SPEED_STEP = 1.0
        private const val GIMBAL_STEP = 15.0
        private val POLAND_CENTER = LatLng(52.0, 19.4)

        private const val PREF_MAX_ALT = "maxAltitude"
        private const val PREF_ALT = "defaultAltitude"
        private const val PREF_SPEED = "defaultSpeed"
        private const val PREF_SATELLITE = "satellite"
        private const val PREF_CAM_SPEED = "cameraMaxPhotoSpeed"
        private const val PREF_CAM_WB = "cameraWhiteBalance"
        private const val PREF_CAM_AE_LOCK = "cameraLockExposure"
        private const val PREF_CAM_LAT = "camLat"
        private const val PREF_CAM_LNG = "camLng"
        private const val PREF_CAM_ZOOM = "camZoom"
    }
}
