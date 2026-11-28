package com.dronemini3.minimission.mission

/**
 * Edytowalny stan planowanej misji + zaznaczony punkt. Bez zaleznosci od Androida/mapy,
 * zeby logike edycji dalo sie testowac na JVM.
 */
class MissionEditor(initial: Mission = Mission()) {

    var mission: Mission = initial
        private set

    /** Indeks zaznaczonego punktu albo null. */
    var selected: Int? = null
        private set

    /**
     * Limit wysokosci ustawiony przez uzytkownika (np. nizszy w strefie z ograniczeniami).
     * Nigdy powyzej [MissionLimits.MAX_ALTITUDE]. Zmieniaj przez [setMaxAltitude].
     */
    var maxAltitude = MissionLimits.MAX_ALTITUDE
        private set

    /** Wartosci dla nowo dodawanych punktow. */
    var defaultAltitude = MissionLimits.DEFAULT_ALTITUDE
        set(v) { field = clampAltitude(v) }
    var defaultSpeed = MissionLimits.DEFAULT_SPEED
        set(v) { field = MissionLimits.clampSpeed(v) }

    val waypoints: List<Waypoint> get() = mission.waypoints
    val selectedWaypoint: Waypoint? get() = selected?.let { waypoints.getOrNull(it) }

    /** Dodaje punkt na koncu trasy i go zaznacza. Zwraca false przy przekroczeniu limitu. */
    fun add(lat: Double, lng: Double): Boolean {
        if (waypoints.size >= MissionLimits.MAX_WAYPOINTS) return false
        setWaypoints(waypoints + Waypoint(lat, lng, defaultAltitude, defaultSpeed))
        selected = waypoints.lastIndex
        return true
    }

    fun select(index: Int?) {
        selected = index?.takeIf { it in waypoints.indices }
    }

    fun moveSelected(lat: Double, lng: Double) = updateSelected { it.copy(lat = lat, lng = lng) }

    fun changeSelectedAltitude(delta: Double) =
        updateSelected { it.copy(altitude = clampAltitude(it.altitude + delta)) }

    fun changeSelectedSpeed(delta: Double) =
        updateSelected { it.copy(speed = MissionLimits.clampSpeed(it.speed + delta)) }

    /** Ustawia zdjecia na odcinku DO zaznaczonego punktu (null = brak) i zdjecie w punkcie. */
    fun setSelectedPhotos(intervalM: Double?, intervalSec: Double?, atWaypoint: Boolean) = updateSelected {
        it.copy(
            photoIntervalM = intervalM?.takeIf { v -> v > 0 },
            photoIntervalSec = intervalSec?.takeIf { v -> v > 0 },
            photoAtWaypoint = atWaypoint,
        )
    }

    /** Zmienia nachylenie kamery; punkt bez ustawionego kata startuje od 0 (poziomo). */
    fun changeSelectedGimbal(delta: Double) =
        updateSelected { it.copy(gimbalPitch = MissionLimits.clampGimbalPitch((it.gimbalPitch ?: 0.0) + delta)) }

    /**
     * Dokladne wartosci zaznaczonego punktu (dialog edycji). [gimbalPitch] null = bez zmiany kamery,
     * [heading] null = kurs wzdluz trasy.
     */
    fun setSelectedValues(altitude: Double, speed: Double, gimbalPitch: Double?, heading: Double?) = updateSelected {
        it.copy(
            altitude = clampAltitude(altitude),
            speed = MissionLimits.clampSpeed(speed),
            gimbalPitch = gimbalPitch?.let(MissionLimits::clampGimbalPitch),
            heading = heading?.let(Headings::norm),
        )
    }

    /**
     * Kopia zaznaczonego punktu tuz za nim, [altitudeDelta] wyzej - lot pionowy (np. wznoszenie
     * nad jednym miejscem ze zdjeciami na kilku wysokosciach). Zaznacza kopie. false = limit punktow.
     */
    fun duplicateSelected(altitudeDelta: Double): Boolean {
        val i = selected ?: return false
        if (waypoints.size >= MissionLimits.MAX_WAYPOINTS) return false
        val copy = waypoints[i].let { it.copy(altitude = clampAltitude(it.altitude + altitudeDelta)) }
        setWaypoints(waypoints.take(i + 1) + copy + waypoints.drop(i + 1))
        selected = i + 1
        return true
    }

    /** Ustawia wysokosc/predkosc wszystkich punktow na obecne wartosci domyslne. */
    fun applyDefaultsToAll() =
        setWaypoints(waypoints.map { it.copy(altitude = defaultAltitude, speed = defaultSpeed) })

    fun deleteSelected() {
        val i = selected ?: return
        setWaypoints(waypoints.filterIndexed { idx, _ -> idx != i })
        selected = null
    }

    /** Wysokosc przelotu do punktu 1; null = jak punkt 1. Przycinana do limitu. */
    fun setTransitAltitude(v: Double?) {
        mission = mission.copy(transitAltitude = v?.let(::clampAltitude))
    }

    fun setFinishAction(action: FinishAction) {
        mission = mission.copy(finishAction = action)
    }

    fun rename(name: String) {
        mission = mission.copy(name = name.trim())
    }

    /** Nowa, pusta misja (bez nazwy - zapis nie nadpisze poprzedniej). Akcja na koniec zostaje. */
    fun clear() {
        mission = mission.copy(name = "", waypoints = emptyList(), survey = null)
        selected = null
    }

    /** Podmienia trase na wygenerowana z obszaru (zapamietuje obszar do ponownej edycji). */
    fun applySurvey(plan: SurveyPlan, generated: List<Waypoint>) {
        mission = mission.copy(waypoints = generated, survey = plan)
        selected = null
    }

    /** Wczytuje misje; punkty powyzej [maxAltitude] sa obnizane. Zwraca liczbe obnizonych punktow. */
    fun load(m: Mission): Int {
        mission = m
        selected = null
        return clampWaypointsToMax()
    }

    /**
     * Ustawia limit wysokosci (przyciety do [MissionLimits.MIN_ALTITUDE]..[MissionLimits.MAX_ALTITUDE]).
     * Punkty trasy i wysokosc domyslna powyzej nowego limitu sa obnizane.
     * @return liczba obnizonych punktow trasy.
     */
    fun setMaxAltitude(v: Double): Int {
        maxAltitude = MissionLimits.clampAltitude(v)
        defaultAltitude = defaultAltitude
        return clampWaypointsToMax()
    }

    private fun clampWaypointsToMax(): Int {
        mission.transitAltitude?.let { if (it > maxAltitude) mission = mission.copy(transitAltitude = maxAltitude) }
        val count = waypoints.count { it.altitude > maxAltitude }
        if (count > 0) setWaypoints(waypoints.map { it.copy(altitude = clampAltitude(it.altitude)) })
        return count
    }

    private fun clampAltitude(v: Double) = v.coerceIn(MissionLimits.MIN_ALTITUDE, maxAltitude)

    private fun updateSelected(transform: (Waypoint) -> Waypoint) {
        val i = selected ?: return
        setWaypoints(waypoints.mapIndexed { idx, wp -> if (idx == i) transform(wp) else wp })
    }

    private fun setWaypoints(list: List<Waypoint>) {
        mission = mission.copy(waypoints = list)
    }
}
