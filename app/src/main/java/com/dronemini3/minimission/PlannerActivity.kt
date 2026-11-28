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
import com.dronemini3.minimission.mission.Headings
import com.dronemini3.minimission.mission.MissionEditor
import com.dronemini3.minimission.mission.MissionJson
import com.dronemini3.minimission.mission.MissionLimits
import com.dronemini3.minimission.mission.MissionStore
import com.dronemini3.minimission.mission.Mission
import com.dronemini3.minimission.mission.RouteFormats
import com.dronemini3.minimission.mission.SurveyError
import com.dronemini3.minimission.mission.SurveyParams
import com.dronemini3.minimission.mission.SurveyPlan
import com.dronemini3.minimission.mission.SurveyPlanner
import com.dronemini3.minimission.mission.WaypointStacks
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
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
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

    private var stacks: List<List<Int>> = emptyList()

    private var is3d = false
    private var cameraFeed: CameraFeed? = null
    private var cameraLarge = false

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
                // Dlugosc strzalki kursu jest stala na ekranie - po zoomie trzeba ja przeliczyc.
                m.addOnCameraIdleListener { style?.let { st -> drawHeading(st) } }
                refresh()
                updateDroneMarker(TelemetryMonitor.live.value)
                // Centruj na telefonie, dopoki uzytkownik nie przyblizyl mapy recznie (np. pierwszy start).
                if (hasLocationPermission()) enableLocation(centerOnFix = m.cameraPosition.zoom < 10)
                else requestLocationPermission()
            }
        }

        setupButtons()
        TelemetryMonitor.live.observe(this) { updateDroneMarker(it); updateFlightUi(); update3d() }
        FlightRecorder.live.observe(this) { drawTrack(it) }
        ConnectionState.aircraftConnected.observe(this) { updateCameraView() }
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

        listOf(SRC_AREA, SRC_AREA_VERTICES, SRC_TRACK, SRC_ROUTE, SRC_HEADING, SRC_WAYPOINTS, SRC_AIRCRAFT)
            .forEach { s.addSource(GeoJsonSource(it)) }

        // Slad trwajacego lotu (pod trasa).
        s.addLayer(LineLayer(LYR_TRACK, SRC_TRACK).withProperties(lineColor(TRACK_COLOR), lineWidth(3f), lineOpacity(0.8f)))
        Map3d.setup(s)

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
        // Kurs zaznaczonego punktu: biala strzalka (pod znacznikiem punktu).
        s.addLayer(
            LineLayer(LYR_HEADING, SRC_HEADING).withProperties(
                lineColor(Color.WHITE), lineWidth(3f),
                lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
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

    /** Nazwy miejsc w jezyku aplikacji (name:en / name:pl), a gdy brak - nazwa lokalna. Numery drog zostaja bez zmian. */
    private fun localizeLabels(s: Style) {
        val localized = if (Lang.polish) "name:pl" else "name:en"
        s.layers.filterIsInstance<SymbolLayer>()
            .filter { it.textField.expression?.toString()?.contains("name:latin") == true }
            .forEach { it.setProperties(textField(coalesce(get(localized), get("name"), get("name:latin")))) }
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
            hit != null -> stacks.getOrNull(hit.getNumberProperty("stack").toInt())
                ?.let { editor.select(WaypointStacks.next(it, editor.selected)) }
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
            drawHeading(s)
            drawArea(s)
            update3d()
        }
        binding.tvStats.text = statsText()
        updateBottomPanel()
        saveDraft()
        binding.btnAddMode.backgroundTintList = ColorStateList.valueOf(if (mode == Mode.POINTS) ACTIVE_COLOR else IDLE_COLOR)
        binding.btnAreaMode.backgroundTintList = ColorStateList.valueOf(if (mode == Mode.AREA) AREA_ACTIVE_COLOR else IDLE_COLOR)
    }

    private fun drawTrack(points: List<com.dronemini3.minimission.mission.TrackPoint>) {
        style?.getSourceAs<GeoJsonSource>(SRC_TRACK)?.setGeoJson(
            FeatureCollection.fromFeatures(
                if (points.size < 2) emptyList()
                else listOf(Feature.fromGeometry(LineString.fromLngLats(points.map { Point.fromLngLat(it.lng, it.lat) })))
            )
        )
    }

    private fun update3d() {
        val s = style ?: return
        if (!is3d) return
        val t = TelemetryMonitor.latest()
        val valid = t.lat != null && t.lng != null && Telemetry.isValidCoord(t.lat, t.lng)
        Map3d.update(s, editor.waypoints, if (valid) t.lat else null, if (valid) t.lng else null, t.altitude)
    }

    /** 3D: pochylona kamera (budynki 3D ze stylu mapy), bryly trasy na wysokosci punktow, obrot mapy. */
    private fun toggle3d() {
        val m = map ?: return
        val s = style ?: return
        is3d = !is3d
        Map3d.setVisible(s, is3d)
        m.uiSettings.isRotateGesturesEnabled = is3d
        m.uiSettings.isTiltGesturesEnabled = is3d
        val cam = m.cameraPosition
        m.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder().target(cam.target).zoom(cam.zoom).tilt(if (is3d) 60.0 else 0.0).bearing(if (is3d) cam.bearing else 0.0).build()
            ),
            600,
        )
        binding.btn3d.setText(if (is3d) R.string.planner_2d else R.string.planner_3d)
        binding.btn3d.backgroundTintList = ColorStateList.valueOf(if (is3d) ACTIVE_COLOR else IDLE_COLOR)
        update3d()
    }

    /** Podglad z kamery drona; Surface zyje tylko, gdy okno jest widoczne. */
    private fun toggleCamera() {
        val show = binding.cameraFrame.visibility != View.VISIBLE
        if (show && cameraFeed == null) {
            // Mapa tez rysuje na wlasnym Surface - bez tego wideo moze trafic pod mape.
            binding.cameraView.setZOrderMediaOverlay(true)
            cameraFeed = CameraFeed(binding.cameraView)
        }
        binding.cameraFrame.visibility = if (show) View.VISIBLE else View.GONE
        binding.btnCamera.backgroundTintList = ColorStateList.valueOf(if (show) ACTIVE_COLOR else IDLE_COLOR)
        updateCameraView()
    }

    /** Bez drona pusty SurfaceView bylby przezroczysty (widac mape) - wtedy czarne tlo z komunikatem. */
    private fun updateCameraView() {
        val connected = ConnectionState.aircraftConnected.value == true
        binding.cameraView.visibility = if (connected) View.VISIBLE else View.GONE
        binding.tvCameraNoSignal.visibility = if (connected) View.GONE else View.VISIBLE
    }

    private fun toggleCameraSize() {
        cameraLarge = !cameraLarge
        binding.cameraFrame.layoutParams = binding.cameraFrame.layoutParams.apply {
            // Duzy: ~60 % wysokosci ekranu w proporcji 16:9.
            val h = if (cameraLarge) (binding.root.height * 0.6).toInt() else dp(144)
            height = h
            width = h * 16 / 9
        }
    }

    private fun drawRoute(s: Style) {
        val wps = editor.waypoints
        // Punkty w tym samym miejscu (lot pionowy) - jeden znacznik z numerem wybranego punktu stosu.
        stacks = WaypointStacks.group(wps)
        s.getSourceAs<GeoJsonSource>(SRC_WAYPOINTS)?.setGeoJson(
            FeatureCollection.fromFeatures(stacks.mapIndexed { si, stack ->
                val shown = editor.selected?.takeIf { it in stack } ?: stack.first()
                val wp = wps[shown]
                Feature.fromGeometry(Point.fromLngLat(wp.lng, wp.lat)).apply {
                    addNumberProperty("stack", si)
                    addStringProperty("label", (shown + 1).toString())
                    addBooleanProperty("selected", shown == editor.selected)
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

    /** Strzalka kursu drona w zaznaczonym punkcie (gdzie patrzy przod i kamera po dolocie). */
    private fun drawHeading(s: Style) {
        val src = s.getSourceAs<GeoJsonSource>(SRC_HEADING) ?: return
        val i = editor.selected
        val wp = editor.selectedWaypoint
        val heading = if (i != null && (mode == Mode.NONE || mode == Mode.POINTS)) Headings.onLegTo(editor.waypoints, i) else null
        val m = map
        if (wp == null || heading == null || m == null) {
            src.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            return
        }
        // Dlugosc w metrach odpowiadajaca HEADING_ARROW_DP na ekranie (niezalezna od zoomu).
        val p = m.projection.toScreenLocation(LatLng(wp.lat, wp.lng))
        val q = m.projection.fromScreenLocation(android.graphics.PointF(p.x + dp(HEADING_ARROW_DP), p.y))
        val len = GeoMath.distance(wp.lat, wp.lng, q.latitude, q.longitude).coerceAtLeast(1.0)
        val base = GeoPoint(wp.lat, wp.lng)
        val tip = GeoMath.offset(base, len, heading)
        val left = GeoMath.offset(tip, len * 0.35, heading + 150)
        val right = GeoMath.offset(tip, len * 0.35, heading - 150)
        fun pt(g: GeoPoint) = Point.fromLngLat(g.lng, g.lat)
        src.setGeoJson(
            FeatureCollection.fromFeatures(
                listOf(
                    Feature.fromGeometry(LineString.fromLngLats(listOf(pt(base), pt(tip)))),
                    Feature.fromGeometry(LineString.fromLngLats(listOf(pt(left), pt(tip), pt(right)))),
                )
            )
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
            append("${s.waypointCount} ${tr("pts", "pkt")} · ${formatDistance(s.distance)} · ${formatDuration(s.durationSec)}")
            if (s.photoCount > 0) append(" · ${s.photoCount} ${tr("photos", "zdj.")}")
            append("\n${tr("max.", "maks.")} ${s.maxAltitude.toInt()}/${editor.maxAltitude.toInt()} m · ${finishShort(m.finishAction)}")
            if (s.waypointCount > 0) append(" · ${tr("to 1:", "do 1:")} ${transitAltitude().toInt()} m")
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
                Locale.US,
                tr(
                    "Area: %d pts · %.2f ha\noverlap %d/%d %% · %.0f m · cam. %.0f°",
                    "Obszar: %d pkt · %.2f ha\npokrycie %d/%d %% · %.0f m · kam. %.0f°",
                ),
                areaVertices.size, ha, (p.frontOverlap * 100).roundToInt(), (p.sideOverlap * 100).roundToInt(),
                p.altitude, p.gimbalPitch,
            )
        } else if (showWaypoint) {
            val leg = editor.waypoints.getOrNull(i!! - 1)?.let { prev ->
                "\n${tr("leg", "odc.")} ${formatDistance(GeoMath.distance(prev.lat, prev.lng, wp!!.lat, wp.lng))}"
            } ?: ""
            val gimbal = wp!!.gimbalPitch?.let { "${it.roundToInt()}°" } ?: "—"
            val photo = (wp.photoIntervalM?.let { " · ${tr("photo", "zdj.")}/${it.roundToInt()} m" } ?: "") +
                (wp.photoIntervalSec?.let { " · ${tr("photo", "zdj.")}/${it.roundToInt()} s" } ?: "") +
                (if (wp.photoAtWaypoint) tr(" · photo at pt", " · zdj. w pkt") else "")
            val hdg = when {
                wp.poi != null -> tr("at centre", "na środek")
                wp.heading != null -> "${wp.heading.roundToInt()}°"
                else -> Headings.onLegTo(editor.waypoints, i)?.let { tr("route ", "trasa ") + "${it.roundToInt()}°" }
                    ?: tr("route", "trasa")
            }
            binding.tvPanel.text = String.format(
                Locale.US, tr("#%d  %s m · %.1f m/s · cam. %s · hdg %s%s%s", "#%d  %s m · %.1f m/s · kam. %s · kurs %s%s%s"),
                i + 1, formatAltitude(wp.altitude), wp.speed, gimbal, hdg, photo, leg,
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
        btn3d.setOnClickListener { toggle3d() }
        btnCamera.setOnClickListener { toggleCamera() }
        cameraFrame.setOnClickListener { toggleCameraSize() }
        cameraView.setOnClickListener { toggleCameraSize() }
        btnMenu.setOnClickListener { showMenu() }

        btnAltDown.setOnClickListener { editor.changeSelectedAltitude(-ALT_STEP); refresh() }
        btnAltUp.setOnClickListener { editor.changeSelectedAltitude(ALT_STEP); refresh() }
        btnEdit.setOnClickListener { showEditDialog() }
        tvPanel.setOnClickListener { if (editor.selected != null) showEditDialog() }
        btnCopyUp.setOnClickListener {
            val from = editor.selected ?: return@setOnClickListener
            if (editor.duplicateSelected(COPY_UP_STEP)) {
                toast(getString(R.string.planner_copied, from + 2, from + 1, COPY_UP_STEP.toInt()))
            } else toast(getString(R.string.planner_max_waypoints))
            refresh()
        }
        btnMove.setOnClickListener {
            moveMode = !moveMode
            if (moveMode) toast(getString(R.string.planner_move_hint))
            refresh()
        }
        btnDelete.setOnClickListener { editor.deleteSelected(); moveMode = false; refresh() }

        btnPhotos.setOnClickListener { showPhotosDialog() }
        btnFly.setOnClickListener { showPreflight() }
        btnFlightStop.setOnClickListener { MissionRunner.stop() }
        btnFlightClose.setOnClickListener { MissionRunner.dismiss() }
        // RTH i Laduj zmieniaja znaczenie i miejsce wg stanu drona (np. "Laduj tutaj" znika po starcie RTH,
        // a "Anuluj powrot" wskakuje pod palec) - tuz po zmianie stukniecie jest ignorowane. STOP dziala zawsze.
        btnFlightRth.setOnClickListener { if (flightButtonsSettled()) onFlightRthClick() }
        // Ten sam przycisk: potwierdzenie przy ochronie ladowania albo "laduj tutaj", gdy dron wisi.
        btnFlightLand.setOnClickListener {
            if (!flightButtonsSettled()) return@setOnClickListener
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

    /** Dokladne wartosci zaznaczonego punktu: wysokosc, predkosc, kat kamery, kurs drona. */
    private fun showEditDialog() {
        val i = editor.selected ?: return
        val wp = editor.selectedWaypoint ?: return
        val form = Form()
        val alt = form.number(
            getString(R.string.edit_altitude, MissionLimits.MIN_ALTITUDE.toInt(), editor.maxAltitude.toInt()), wp.altitude,
        )
        val speed = form.number(
            getString(R.string.edit_speed, MissionLimits.MIN_SPEED.toInt(), MissionLimits.MAX_SPEED.toInt()), wp.speed,
        )
        val gimbal = form.optionalNumber(getString(R.string.edit_gimbal), wp.gimbalPitch, signed = true)
        var headingGroup: RadioGroup? = null
        var fixed: RadioButton? = null
        var headingValue: EditText? = null
        if (wp.poi != null) {
            form.note(getString(R.string.edit_heading_poi))
        } else {
            val group = RadioGroup(this).also { form.add(it) }
            fun radio(textRes: Int) = RadioButton(this).apply { id = View.generateViewId(); setText(textRes) }.also { group.addView(it) }
            val route = radio(R.string.edit_heading_route)
            val fixedBtn = radio(R.string.edit_heading_fixed)
            val current = wp.heading ?: Headings.onLegTo(editor.waypoints, i) ?: 0.0
            val value = form.number(getString(R.string.edit_heading_value), current.roundToInt().toDouble())
            group.check(if (wp.heading != null) fixedBtn.id else route.id)
            value.isEnabled = wp.heading != null
            group.setOnCheckedChangeListener { _, id -> value.isEnabled = id == fixedBtn.id }
            headingGroup = group; fixed = fixedBtn; headingValue = value
        }
        form.note(getString(R.string.edit_heading_note))

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.edit_title, i + 1))
            .setView(form.view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val heading = if (headingGroup != null && headingGroup.checkedRadioButtonId == fixed?.id) {
                    headingValue?.number() ?: wp.heading ?: 0.0
                } else null
                editor.setSelectedValues(
                    altitude = alt.number() ?: wp.altitude,
                    speed = speed.number() ?: wp.speed,
                    gimbalPitch = if (gimbal.text.isBlank()) null else gimbal.number() ?: wp.gimbalPitch,
                    heading = if (wp.poi != null) wp.heading else heading,
                )
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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
            appendLine(if (simulator) tr("Mode: SIMULATOR", "Tryb: SYMULATOR") else tr("Mode: REAL FLIGHT", "Tryb: LOT RZECZYWISTY"))
            appendLine(
                "${s.waypointCount} ${tr("pts", "pkt")} · ${formatDistance(s.distance)} · ${tr("approx.", "ok.")} ${formatDuration(s.durationSec)} · " +
                    "${tr("max.", "maks.")} ${s.maxAltitude.toInt()} m"
            )
            if (s.photoCount > 0) appendLine(tr("Photos: approx. ", "Zdjęć: ok. ") + s.photoCount)
            editor.waypoints.firstOrNull()?.let { first ->
                appendLine(
                    tr("Take-off: straight up to ", "Start: pionowo w górę na ") + "${transitAltitude().toInt()} m" +
                        tr(", then to point 1", ", potem do punktu 1") +
                        if (transitAltitude() > first.altitude + 0.5) tr(" and down to ", " i w dół na ") + "${first.altitude.toInt()} m" else ""
                )
            }
            appendLine(tr("At the end: ", "Na koniec: ") + finishLabel(editor.mission.finishAction))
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
        // Komunikat po misji na ziemi mozna zamknac (inaczej zaslania mape).
        binding.btnFlightClose.visibility = if (!active && !flying) View.VISIBLE else View.GONE
        val hovering = !active && flying && !returning && !landing && !needsConfirm
        setFlightButton(
            binding.btnFlightLand, needsConfirm || hovering,
            if (needsConfirm) R.string.flight_confirm_landing else R.string.flight_land_here,
        )
        // RTH tylko w powietrzu; w trakcie powrotu ten sam przycisk go przerywa.
        setFlightButton(
            binding.btnFlightRth, flying && !needsConfirm,
            when {
                returning -> R.string.flight_cancel_rth
                landing -> R.string.flight_cancel_landing
                else -> R.string.flight_rth
            },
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
            "\n${tr("Photos", "Zdjęcia")}: ${s.photosOk}" + if (s.photosFailed > 0) " (${tr("errors", "błędy")}: ${s.photosFailed})" else ""
        } else ""
        // Ostatni blad akcji tylko gdy dron jest jeszcze w powietrzu (na ziemi juz nieistotny).
        val notice = if (flying && s.notice.isNotEmpty()) "\n${s.notice}" else ""
        binding.tvFlight.text = main + notice + photos

        // Przelaczenie edycji tylko przy zmianie aktywnosci (refresh zapisuje szkic - nie przy kazdej telemetrii).
        if (active != flightUiActive) {
            flightUiActive = active
            // W locie chowamy tylko edycje - Kamera, 3D, Dron, Mapa zostaja (wtedy sa najbardziej potrzebne).
            val edit = if (active) View.GONE else View.VISIBLE
            listOf(binding.btnAddMode, binding.btnAreaMode, binding.btnFly, binding.btnMenu)
                .forEach { it.visibility = edit }
            if (active) binding.panelBottom.visibility = View.GONE else refresh()
        }
    }

    private var flightUiActive = false

    /** Chwila ostatniej zmiany widocznosci/napisu przyciskow Laduj/RTH. */
    private var flightButtonsChangedAt = 0L

    private fun setFlightButton(button: android.widget.Button, visible: Boolean, textRes: Int) {
        val visibility = if (visible) View.VISIBLE else View.GONE
        val text = getString(textRes)
        if (button.visibility != visibility || button.text.toString() != text) {
            button.visibility = visibility
            button.text = text
            flightButtonsChangedAt = SystemClock.elapsedRealtime()
        }
    }

    private fun flightButtonsSettled() = SystemClock.elapsedRealtime() - flightButtonsChangedAt >= FLIGHT_BUTTON_GUARD_MS

    private fun onFlightRthClick() {
        val state = TelemetryMonitor.latest().goHomeState
        when (state) {
            "RETURNING_TO_HOME" -> MissionRunner.cancelReturnHome()
            // Ladowanie (automatyczne albo koncowka RTH) przerywa sie inna komenda niz powrot.
            "LANDING" -> MissionRunner.cancelLanding()
            else -> MissionRunner.returnHome()
        }
    }

    // ---------- Menu ----------

    private fun showMenu() {
        val items = mutableListOf<Pair<Int, () -> Unit>>(
            R.string.menu_new to { newMission() },
            R.string.menu_settings to { showSettingsDialog() },
            R.string.menu_survey_params to { showSurveyParamsDialog() },
            R.string.planner_save to { showSaveDialog() },
            R.string.planner_load to { showLoadDialog() },
            R.string.menu_export_kml to { export(RouteFormats.exportKml(editor.mission).toByteArray(), exportName("kml")) },
            R.string.menu_export_csv to { export(RouteFormats.exportLitchiCsv(editor.mission).toByteArray(), exportName("csv")) },
            R.string.menu_tracks to { showTracks() },
            R.string.language_switch to { LanguageSwitch.toggle() },
            R.string.planner_clear to {
                if (editor.waypoints.isNotEmpty() || editor.mission.survey != null) {
                    confirm(R.string.planner_clear_confirm) { editor.clear(); areaVertices.clear(); moveMode = false; refresh() }
                }
            },
        )
        AlertDialog.Builder(this)
            .setItems(items.map { getString(it.first) }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    /** Nowa trasa: czysci mape (po potwierdzeniu, gdy jest co stracic). Zapisane misje zostaja w "Wczytaj". */
    private fun newMission() {
        val doClear = { editor.clear(); areaVertices.clear(); setMode(Mode.NONE) }
        if (editor.waypoints.isNotEmpty() || editor.mission.survey != null) {
            confirm(R.string.planner_clear_confirm) { doClear() }
        } else doClear()
    }

    // ---------- Eksport / slady ----------

    /** Plik czekajacy na wybor miejsca zapisu w systemowym oknie "Zapisz jako". */
    private var pendingExport: ByteArray? = null

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val bytes = pendingExport
        pendingExport = null
        if (uri == null || bytes == null) return@registerForActivityResult
        runCatching { contentResolver.openOutputStream(uri)?.use { it.write(bytes) } }
            .onSuccess { toast(getString(R.string.export_done, uri.lastPathSegment ?: "")) }
            .onFailure { toast(getString(R.string.export_error, it.message ?: "")) }
    }

    private fun export(bytes: ByteArray, fileName: String) {
        pendingExport = bytes
        exportLauncher.launch(fileName)
    }

    private fun exportName(ext: String) = (editor.mission.name.ifBlank { tr("mission", "misja") }).replace(Regex("[^\\p{L}\\p{N} _-]"), "_") + ".$ext"

    private fun showTracks() {
        val files = FlightRecorder.list()
        if (files.isEmpty()) return toast(getString(R.string.tracks_empty))
        AlertDialog.Builder(this)
            .setTitle(R.string.tracks_title)
            .setItems(files.map { "${it.nameWithoutExtension} · ${it.length() / 1024} KB" }.toTypedArray()) { _, which ->
                val f = files[which]
                export(f.readBytes(), f.name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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
            appendLine(String.format(Locale.US, tr("Area: %.2f ha", "Obszar: %.2f ha"), result.areaM2 / 10_000))
            appendLine(tr("Lines: ", "Linie: ") + result.lineCount + tr(" · direction ", " · kierunek ") + "${params.directionDeg.roundToInt()}°" +
                if (params.crossGrid) " + ${(params.directionDeg + 90).roundToInt() % 180}°" else "")
            appendLine(String.format(Locale.US, tr("Altitude: %.0f m · camera %.0f°", "Wysokość: %.0f m · kamera %.0f°"), result.altitude, params.gimbalPitch))
            appendLine(String.format(Locale.US, tr("Resolution: approx. %.1f cm/px", "Rozdzielczość: ok. %.1f cm/px"), result.gsdCm))
            appendLine(String.format(Locale.US, tr("Line spacing: %.1f m · photo every %.1f m", "Rozstaw linii: %.1f m · zdjęcie co %.1f m"), result.lineSpacing, result.photoSpacing))
            appendLine(tr("Photos: approx. ", "Zdjęć: ok. ") + s.photoCount)
            appendLine(tr("Route: ", "Trasa: ") + formatDistance(s.distance) + tr(" · time approx. ", " · czas ok. ") + formatDuration(s.durationSec))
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
        val transit = form.optionalNumber(getString(R.string.planner_transit_alt), editor.mission.transitAltitude)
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
                editor.setTransitAltitude(if (transit.text.isBlank()) null else transit.number())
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
                val save = {
                    editor.rename(name)
                    store.save(editor.mission)
                    toast(getString(R.string.planner_saved, name))
                    refresh()
                }
                if (store.exists(name)) {
                    AlertDialog.Builder(this)
                        .setMessage(getString(R.string.planner_overwrite, name))
                        .setPositiveButton(android.R.string.ok) { _, _ -> save() }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else save()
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

        /** Pole liczbowe, ktore moze zostac puste (null = puste). */
        fun optionalNumber(label: String, value: Double?, signed: Boolean = false): EditText =
            number(label, value ?: 0.0, signed).apply { if (value == null) setText("") }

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

    /** Wysokosc, na ktorej dron leci od startu do punktu 1. */
    private fun transitAltitude() =
        maxOf(editor.mission.transitAltitude ?: 0.0, editor.waypoints.firstOrNull()?.altitude ?: 0.0)

    private fun finishShort(a: FinishAction) = when (a) {
        FinishAction.RETURN_HOME -> "RTH"
        FinishAction.HOVER -> tr("hover", "zawis")
        FinishAction.LAND -> tr("land", "lądow.")
    }

    /** Wysokosc z dokladnoscia do 0,1 m (bez ",0" dla pelnych metrow). */
    private fun formatAltitude(a: Double) =
        if (a % 1.0 == 0.0) a.toInt().toString() else String.format(Locale.US, "%.1f", a)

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
        private const val SRC_TRACK = "track-src"
        private const val SRC_HEADING = "heading-src"
        private const val LYR_HEADING = "heading"
        private const val LYR_TRACK = "track"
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
        private val TRACK_COLOR = Color.parseColor("#E040FB")
        private val IDLE_COLOR = Color.parseColor("#CC263238")

        private const val TOUCH_RADIUS_DP = 20
        /** Przyciski W−/W+: co 1 m; dokladna wartosc (np. 37,5 m) w dialogu Edytuj. */
        private const val ALT_STEP = 1.0
        private const val COPY_UP_STEP = 10.0
        private const val FLIGHT_BUTTON_GUARD_MS = 1000L
        private const val HEADING_ARROW_DP = 42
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
