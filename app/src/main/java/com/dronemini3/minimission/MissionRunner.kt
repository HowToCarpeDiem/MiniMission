package com.dronemini3.minimission

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.MutableLiveData
import com.dronemini3.minimission.mission.FinishAction
import com.dronemini3.minimission.mission.Mission
import com.dronemini3.minimission.mission.MissionAction
import com.dronemini3.minimission.mission.MissionController
import com.dronemini3.minimission.mission.MissionPhase
import com.dronemini3.minimission.mission.AircraftState
import com.dronemini3.minimission.mission.CameraSettings
import com.dronemini3.minimission.mission.WhiteBalance
import com.dronemini3.minimission.mission.StickAxes
import com.dronemini3.minimission.mission.VelocityCommand
import dji.sdk.keyvalue.key.CameraKey
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.GimbalKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.value.camera.CameraFlatMode
import dji.sdk.keyvalue.value.camera.CameraShootPhotoMode
import dji.sdk.keyvalue.value.camera.CameraWhiteBalanceInfo
import dji.sdk.keyvalue.value.camera.PhotoRatio
import dji.sdk.keyvalue.value.camera.CameraWhiteBalanceMode
import dji.sdk.keyvalue.value.common.EmptyMsg
import dji.sdk.keyvalue.value.flightcontroller.FlightControlAuthorityChangeReason
import dji.sdk.keyvalue.value.flightcontroller.FlightCoordinateSystem
import dji.sdk.keyvalue.value.flightcontroller.RollPitchControlMode
import dji.sdk.keyvalue.value.flightcontroller.VerticalControlMode
import dji.sdk.keyvalue.value.flightcontroller.VirtualStickFlightControlParam
import dji.sdk.keyvalue.value.flightcontroller.YawControlMode
import dji.sdk.keyvalue.value.gimbal.GimbalAngleRotation
import dji.sdk.keyvalue.value.gimbal.GimbalAngleRotationMode
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.KeyManager
import dji.v5.manager.aircraft.virtualstick.VirtualStickManager
import dji.v5.manager.aircraft.virtualstick.VirtualStickState
import dji.v5.manager.aircraft.virtualstick.VirtualStickStateListener
import java.util.Locale

/**
 * Wykonanie misji przez Virtual Stick: [MissionController] liczy predkosci, tu sa wysylane do drona
 * (10 Hz) razem z akcjami aparatu i gimbala. Zawiera tez test osi w symulatorze.
 *
 * Bezpieczenstwo: kazde przerwanie ([stop]) = zero predkosci + oddanie sterowania pilotowi (dron wisi).
 * Przejecie sterowania przez pilota (przycisk RTH na RC-N1, przelacznik trybu) konczy misje.
 */
object MissionRunner {

    private const val TAG = "MissionRunner"
    private const val TICK_MS = 100L
    private const val TAKEOFF_TIMEOUT_MS = 20_000L
    private const val TAKEOFF_MIN_ALT = 1.0
    /** Po starcie DJI chwila na ustabilizowanie, zanim przejmiemy sterowanie. */
    private const val AFTER_TAKEOFF_SETTLE_MS = 1500L
    /**
     * SDK zglasza tylko zmiany - nieruchomy dron (np. zawis w symulatorze) moze chwile milczec,
     * wiec limit jest dlugi; utrata polaczenia jest wykrywana osobno i natychmiast.
     */
    private const val STALE_TELEMETRY_MS = 10_000L
    private const val LOW_BATTERY_RTH_PERCENT = 25
    private const val PREF_AXES = "stickAxes"

    enum class State { IDLE, STARTING, TAKING_OFF, RUNNING, AXIS_TEST, DONE, ABORTED }

    data class Status(
        val state: State = State.IDLE,
        val text: String = "",
        val photosOk: Int = 0,
        val photosFailed: Int = 0,
        /** Ostatni blad akcji DJI (zastepowany, nie dopisywany). */
        val notice: String = "",
    ) {
        val isActive get() = state in setOf(State.STARTING, State.TAKING_OFF, State.RUNNING, State.AXIS_TEST)
    }

    val status = MutableLiveData(Status())
    val axesLive = MutableLiveData<StickAxes?>(null)

    /** Mapowanie osi z testu w symulatorze; null = test nie wykonany -> misje zablokowane. */
    var axes: StickAxes? = null
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var cameraSettings = CameraSettings()
    private var exposureLocked = false
    /** Osobny handler dla ponowien zdjec - stopLoop() czysci [handler], a ponowienie ma przezyc tick. */
    private val photoHandler = Handler(Looper.getMainLooper())
    private const val PHOTO_RETRY_MS = 800L
    private const val CAMERA_SETTLE_MS = 1500L
    private const val GIMBAL_CHECK_MS = 1500L
    private const val CANCEL_VERIFY_MS = 1500L
    private const val GIMBAL_TOLERANCE_DEG = 5.0
    /**
     * Tuz po wlaczeniu symulatora (i pewnie po wlaczeniu drona) start jest odrzucany kodem -7
     * przez ~10-15 s (dron sie przygotowuje) - ponawiamy co [TAKEOFF_RETRY_MS] do [TAKEOFF_RETRIES] razy.
     */
    private const val TAKEOFF_RETRY_MS = 3000L
    private const val TAKEOFF_RETRIES = 7
    private var prefs: SharedPreferences? = null
    private var current = Status()
    private var controller: Controller? = null
    private var finishAction = FinishAction.RETURN_HOME
    private var virtualStickOn = false

    private val vsListener = object : VirtualStickStateListener {
        override fun onVirtualStickStateUpdate(state: VirtualStickState) {
            Log.i(TAG, "VS state: enabled=${state.isVirtualStickEnable} owner=${state.currentFlightControlAuthorityOwner}")
            // Pilot odebral sterowanie w trakcie misji -> konczymy (nie walczymy o sterowanie).
            if (virtualStickOn && !state.isVirtualStickEnable && current.isActive) {
                virtualStickOn = false
                abort(tr("The remote took over control – mission interrupted, drone is hovering.", "Sterowanie przejął pilot – misja przerwana, dron wisi."))
            }
        }

        override fun onChangeReasonUpdate(reason: FlightControlAuthorityChangeReason) {
            Log.i(TAG, "Authority change reason: $reason")
        }
    }

    /** Wolane po rejestracji SDK. */
    fun init(context: Context) {
        prefs = context.getSharedPreferences("runner", Context.MODE_PRIVATE)
        axes = StickAxes.decode(prefs?.getString(PREF_AXES, null))
        axesLive.postValue(axes)
        VirtualStickManager.getInstance().setVirtualStickStateListener(vsListener)
    }

    // ---------- Misja ----------

    fun start(mission: Mission, camera: CameraSettings = CameraSettings()) {
        if (current.isActive) return
        val ax = axes ?: return abort(tr("No axis test.", "Brak testu osi."))
        cameraSettings = camera
        exposureLocked = false
        controller = Controller.Mission(
            MissionController(
                mission.waypoints,
                MissionController.Config(maxPhotoLegSpeed = camera.maxPhotoSpeed, transitAltitude = mission.transitAltitude),
            ),
            ax, mission.waypoints.size,
        )
        finishAction = mission.finishAction
        setStatus(Status(State.STARTING, tr("Preparing the camera…", "Przygotowanie aparatu…")))
        prepareCamera()
        // Start dopiero po przelaczeniu aparatu - komenda startu wyslana w trakcie zmiany trybu
        // aparatu zwrocila SYSTEM_ERROR (test w symulatorze 2026-09-29).
        handler.postDelayed({
            if (current.isActive) takeOffIfNeeded { enableVirtualStick { setStatus(current.copy(state = State.RUNNING)); tick() } }
        }, CAMERA_SETTLE_MS)
    }

    /** Przycisk STOP: natychmiast zero predkosci i oddanie sterowania - dron wisi w miejscu. */
    fun stop(reason: String = tr("Stopped – drone is hovering, use the remote.", "Zatrzymano – dron wisi, steruj pilotem.")) = abort(reason)

    /** Zamkniecie komunikatu po misji (dron na ziemi) - panel lotu znika. */
    fun dismiss() {
        if (!current.isActive) setStatus(Status())
    }

    /** Przerwanie i powrot do punktu startu. */
    fun returnHome() {
        stopLoop()
        releaseControl {
            action(FlightControllerKey.KeyStartGoHome, tr("return home", "powrót do startu"), ::goingHome)
        }
        // Bez statycznego tekstu - panel pokazuje rzeczywisty stan powrotu z telemetrii.
        setStatus(current.copy(state = State.ABORTED, text = ""))
    }

    /** Ochrona ladowania: dron wisi ~0,5 m nad ziemia i czeka - potwierdzenie laduje. */
    fun confirmLanding() = action(FlightControllerKey.KeyConfirmLanding, tr("landing confirmation", "potwierdzenie lądowania")) {
        TelemetryMonitor.latest().let { it.landingConfirmationNeeded != true || it.isFlying == false }
    }

    /** Automatyczne ladowanie w miejscu (np. po STOP blisko pilota). */
    fun landHere() {
        if (current.isActive) return
        action(FlightControllerKey.KeyStartAutoLanding, tr("landing", "lądowanie"), ::landingOrLanded)
    }

    /** Przerwanie automatycznego ladowania - dron zawisa, steruje pilot. */
    fun cancelLanding() {
        KeyManager.getInstance().performAction(
            KeyTools.createKey(FlightControllerKey.KeyStopAutoLanding),
            object : CommonCallbacks.CompletionCallbackWithParam<EmptyMsg> {
                override fun onSuccess(result: EmptyMsg?) {
                    Log.i(TAG, "Action ok: cancel landing")
                    if (current.notice.isNotEmpty()) setStatus(current.copy(notice = ""))
                }

                // Test 2026-10-17: REQUEST_TIMEOUT, a dron i tak sie zatrzymal - brak odpowiedzi to nie porazka.
                // Po chwili sprawdzamy telemetrie; jesli dalej laduje (np. koncowka RTH), probujemy przerwac powrot.
                override fun onFailure(error: IDJIError) {
                    Log.w(TAG, "Stop auto landing reported $error - verifying")
                    photoHandler.postDelayed({
                        if (TelemetryMonitor.latest().goHomeState == "LANDING") {
                            action(FlightControllerKey.KeyStopGoHome, tr("cancel landing", "anulowanie lądowania")) {
                                TelemetryMonitor.latest().goHomeState != "LANDING"
                            }
                        } else {
                            Log.i(TAG, "Landing stopped despite error report")
                        }
                    }, CANCEL_VERIFY_MS)
                }
            },
        )
    }

    /** Przerwanie trwajacego powrotu do domu - dron zawisa, steruje pilot. */
    fun cancelReturnHome() = action(FlightControllerKey.KeyStopGoHome, tr("cancel return", "anulowanie powrotu")) {
        TelemetryMonitor.latest().goHomeState != "RETURNING_TO_HOME"
    }

    private fun goingHome() = TelemetryMonitor.latest().goHomeState.let { it == "RETURNING_TO_HOME" || it == "LANDING" }

    private fun landingOrLanded() = TelemetryMonitor.latest().let {
        it.isFlying == false || it.goHomeState == "LANDING" || it.flightMode?.contains("LANDING", ignoreCase = true) == true
    }

    private fun tick() {
        val c = controller ?: return
        if (!current.isActive) return

        val now = SystemClock.elapsedRealtime()
        if (ConnectionState.aircraftConnected.value == false) return abort(tr("Lost connection to the drone – its own failsafe (RTH) takes over.", "Utrata połączenia z dronem – działa jego własne zabezpieczenie (RTH)."))
        if (now - TelemetryMonitor.lastUpdateMs > STALE_TELEMETRY_MS) return abort(tr("No telemetry – mission interrupted, drone is hovering.", "Brak telemetrii – misja przerwana, dron wisi."))
        val t = TelemetryMonitor.latest()
        // Przejecie przez pilota / DJI (RTH, ladowanie) - nie czekamy na powiadomienie Virtual Stick.
        Takeover.reason(t)?.let { return abort(it) }
        if (t.lat == null || t.lng == null || !Telemetry.isValidCoord(t.lat, t.lng)) return abort(tr("GPS position lost – drone is hovering.", "Utrata pozycji GPS – dron wisi."))
        val state = AircraftState(t.lat, t.lng, t.altitude ?: 0.0, t.yaw ?: 0.0, now / 1000.0)

        when (c) {
            is Controller.Mission -> {
                val battery = t.batteryPercent
                if (battery != null && battery < LOW_BATTERY_RTH_PERCENT) {
                    stopLoop()
                    releaseControl { action(FlightControllerKey.KeyStartGoHome, tr("return home", "powrót do startu"), ::goingHome) }
                    setStatus(current.copy(state = State.ABORTED, text = tr("Battery $battery % – returning home.", "Bateria $battery % – powrót do startu.")))
                    return
                }
                val out = c.controller.update(state)
                out.actions.forEach(::perform)
                if (out.phase == MissionPhase.FINISHED) return finishMission()
                send(c.axes, out.command)
                setStatus(
                    current.copy(
                        text = String.format(
                            Locale.US, tr("%s · point %d/%d · %.0f m · alt. %.0f m", "%s · punkt %d/%d · %.0f m · wys. %.0f m"),
                            phaseLabel(out.phase), out.targetIndex + 1, c.total, out.distanceToTarget, state.altitude,
                        )
                    )
                )
            }
            is Controller.AxisTest -> if (!c.step(state)) return
        }
        handler.postDelayed(::tick, TICK_MS)
    }

    private fun finishMission() {
        if (exposureLocked) setExposureLock(false)
        stopLoop()
        val text = when (finishAction) {
            FinishAction.RETURN_HOME -> tr("Mission complete – returning home.", "Misja zakończona – powrót do startu.")
            FinishAction.LAND -> tr("Mission complete – landing.", "Misja zakończona – lądowanie.")
            FinishAction.HOVER -> tr("Mission complete – drone is hovering, use the remote.", "Misja zakończona – dron wisi, steruj pilotem.")
        }
        setStatus(current.copy(state = State.DONE, text = text))
        releaseControl {
            when (finishAction) {
                FinishAction.RETURN_HOME -> action(FlightControllerKey.KeyStartGoHome, tr("return home", "powrót do startu"), ::goingHome)
                FinishAction.LAND -> action(FlightControllerKey.KeyStartAutoLanding, tr("landing", "lądowanie"), ::landingOrLanded)
                FinishAction.HOVER -> Unit
            }
        }
    }

    private fun abort(reason: String) {
        if (exposureLocked) setExposureLock(false)
        Log.w(TAG, "Abort: $reason")
        stopLoop()
        releaseControl()
        setStatus(current.copy(state = State.ABORTED, text = reason))
    }

    // ---------- Test osi (tylko symulator) ----------

    /**
     * W symulatorze: start (jesli trzeba), potem kolejno +pitch i +roll po [AXIS_TEST_SPEED] m/s,
     * pomiar przesuniecia GPS i zapis mapowania osi. Na koniec dron wisi.
     */
    fun runAxisTest() {
        if (current.isActive) return
        if (!SimulatorControl.isEnabled()) return setStatus(Status(State.ABORTED, tr("The axis test only runs with the simulator on.", "Test osi tylko przy włączonym symulatorze.")))
        controller = Controller.AxisTest()
        setStatus(Status(State.STARTING, tr("Axis test: take-off…", "Test osi: start…")))
        takeOffIfNeeded { enableVirtualStick { setStatus(current.copy(state = State.AXIS_TEST)); tick() } }
    }

    private const val AXIS_TEST_SPEED = 2.0

    private sealed interface Controller {
        class Mission(val controller: MissionController, val axes: StickAxes, val total: Int) : Controller

        /** Sekwencja: pauza, +pitch, pauza, +roll, pauza. Zwraca false, gdy test sie zakonczyl. */
        class AxisTest : Controller {
            private var stepIndex = 0
            private var stepStart = -1.0
            private var startLat = 0.0
            private var startLng = 0.0
            private var yaw = 0.0
            private val moved = mutableMapOf<String, Pair<Double, Double>>()

            private data class Step(val name: String, val sec: Double, val pitch: Double, val roll: Double)

            private val steps = listOf(
                Step("pauza", 2.0, 0.0, 0.0),
                Step("pitch", 3.0, AXIS_TEST_SPEED, 0.0),
                Step("pauza", 3.0, 0.0, 0.0),
                Step("roll", 3.0, 0.0, AXIS_TEST_SPEED),
                Step("pauza", 2.0, 0.0, 0.0),
            )

            fun step(s: AircraftState): Boolean {
                if (stepStart < 0) { stepStart = s.timeSec; startLat = s.lat; startLng = s.lng; yaw = s.yaw }
                val st = steps[stepIndex]
                if (s.timeSec - stepStart >= st.sec) {
                    // Koniec kroku: zapisz przesuniecie (tylko kroki z ruchem).
                    if (st.name != "pauza") moved[st.name] = MissionController.offset(startLat, startLng, s.lat, s.lng)
                    stepIndex++
                    stepStart = s.timeSec; startLat = s.lat; startLng = s.lng
                    if (stepIndex >= steps.size) { finishAxisTest(moved); return false }
                }
                val cur = steps[stepIndex]
                sendRaw(cur.pitch, cur.roll, 0.0, yaw)
                setStatus(current.copy(text = tr("Axis test: ", "Test osi: ") + (if (cur.name == "pauza") tr("pause", "pauza") else cur.name) + "…"))
                return true
            }
        }
    }

    private fun finishAxisTest(moved: Map<String, Pair<Double, Double>>) {
        stopLoop()
        releaseControl()
        val p = moved["pitch"] ?: (0.0 to 0.0)
        val r = moved["roll"] ?: (0.0 to 0.0)
        val sec = 3.0
        val result = StickAxes.fromMeasurement(p.first / sec, p.second / sec, r.first / sec, r.second / sec)
        val measured = String.format(
            Locale.US, "pitch → %.1f m N, %.1f m E; roll → %.1f m N, %.1f m E",
            p.first, p.second, r.first, r.second,
        )
        Log.i(TAG, "Axis test: $measured -> $result")
        if (result != null) {
            axes = result
            axesLive.postValue(result)
            prefs?.edit()?.putString(PREF_AXES, result.encode())?.apply()
            setStatus(Status(State.DONE, tr("Axis test OK: ", "Test osi OK: ") + "${result.describe()}\n($measured)"))
        } else {
            setStatus(Status(State.ABORTED, tr("Axis test inconclusive – repeat it.", "Test osi nierozstrzygnięty – powtórz.") + "\n($measured)"))
        }
    }

    // ---------- DJI: start, Virtual Stick, aparat, gimbal ----------

    /** Start DJI (jesli dron jest na ziemi) z ponowieniami - dron chwile po wlaczeniu odrzuca start (SYSTEM_ERROR -7). */
    private fun takeOffIfNeeded(retriesLeft: Int = TAKEOFF_RETRIES, then: () -> Unit) {
        val t = TelemetryMonitor.latest()
        if (t.isFlying == true && (t.altitude ?: 0.0) >= TAKEOFF_MIN_ALT) return then()
        setStatus(current.copy(state = State.TAKING_OFF, text = tr("Taking off…", "Start…")))
        KeyManager.getInstance().performAction(
            KeyTools.createKey(FlightControllerKey.KeyStartTakeoff),
            object : CommonCallbacks.CompletionCallbackWithParam<EmptyMsg> {
                override fun onSuccess(result: EmptyMsg?) = waitAirborne(SystemClock.elapsedRealtime(), then)
                override fun onFailure(error: IDJIError) {
                    Log.w(TAG, "Takeoff failed (retries left $retriesLeft): $error")
                    logTakeoffDiagnostics()
                    if (retriesLeft > 0 && current.isActive) {
                        setStatus(current.copy(text = tr("Waiting for the drone to be ready for take-off…", "Czekam na gotowość drona do startu…") + " (${TAKEOFF_RETRIES - retriesLeft + 1}/$TAKEOFF_RETRIES)"))
                        handler.postDelayed({ if (current.isActive) takeOffIfNeeded(retriesLeft - 1, then) }, TAKEOFF_RETRY_MS)
                    } else {
                        // SDK podaje tylko ogolny kod - dolaczamy ostrzezenia DJI, ktore zwykle sa prawdziwym powodem.
                        val why = listOfNotNull(takeoffBlockReason(), AircraftHealth.summary().ifEmpty { null }).joinToString("; ")
                        abort(
                            tr("DJI refused take-off", "DJI odrzucił start") + " (${error.errorCode()}). " +
                                if (why.isNotEmpty()) tr("Reason reported by the drone: ", "Powód wg drona: ") + why
                                else tr(
                                    "The drone gave no reason – try taking off with DJI Fly at this spot.",
                                    "Dron nie podał powodu – spróbuj wystartować w DJI Fly w tym miejscu.",
                                )
                        )
                    }
                }
            },
        )
    }

    /** Stan drona w chwili odrzuconego startu - SDK zwraca tylko ogolny SYSTEM_ERROR. */
    private fun logTakeoffDiagnostics() {
        val km = KeyManager.getInstance()
        val t = TelemetryMonitor.latest()
        val lowWarn = km.getValue(KeyTools.createKey(FlightControllerKey.KeyIsLowBatteryWarning))
        val lowThreshold = km.getValue(KeyTools.createKey(FlightControllerKey.KeyLowBatteryWarningThreshold))
        val goHome = km.getValue(KeyTools.createKey(FlightControllerKey.KeyGoHomeStatus))
        Log.w(
            TAG,
            "Takeoff diag: battery=${t.batteryPercent}% rcBattery=${t.rcBatteryPercent}% lowBatteryWarning=$lowWarn threshold=$lowThreshold% " +
                "flying=${t.isFlying} motors=${t.motorsOn} mode=${t.flightMode} gps=${t.satellites}/${t.gpsLevel} goHome=$goHome",
        )
        Log.w(TAG, "Takeoff diag health: " + AircraftHealth.refresh().joinToString { "[${it.level}] ${it.code} ${it.title}: ${it.description}" } +
            " | flySafe: " + AircraftHealth.flySafe.value.orEmpty().joinToString())
        Log.w(
            TAG,
            "Takeoff diag FC: takeoffFailure=${km.getValue(KeyTools.createKey(FlightControllerKey.KeyTakeoffFailureError))} " +
                "motorStartFailure=${km.getValue(KeyTools.createKey(FlightControllerKey.KeyMotorStartFailureError))} " +
                "notAllowMotorStart=${km.getValue(KeyTools.createKey(FlightControllerKey.KeyNotAllowMotorStart))} " +
                "lockMotors=${km.getValue(KeyTools.createKey(FlightControllerKey.KeyLockMotors))} " +
                "firstTakeOffNeedProhibit=${km.getValue(KeyTools.createKey(FlightControllerKey.KeyFirstTakeOffNeedProhibit))} " +
                "firstTakeOffCheckedBlade=${km.getValue(KeyTools.createKey(FlightControllerKey.KeyFirstTakeOffHadCheckedBlade))} " +
                "armPresent=${km.getValue(KeyTools.createKey(FlightControllerKey.KeyArmPresentReqTakeOff))}",
        )
    }

    /** Konkretny powod odmowy startu wg kontrolera lotu (po polsku) albo null. */
    private fun takeoffBlockReason(): String? {
        val km = KeyManager.getInstance()
        val code = km.getValue(KeyTools.createKey(FlightControllerKey.KeyTakeoffFailureError))?.name
            ?: km.getValue(KeyTools.createKey(FlightControllerKey.KeyMotorStartFailureError))?.name
        return TakeoffFailure.describe(code)
    }

    private fun waitAirborne(since: Long, then: () -> Unit) {
        if (!current.isActive) return
        val t = TelemetryMonitor.latest()
        if (t.isFlying == true && (t.altitude ?: 0.0) >= TAKEOFF_MIN_ALT) {
            handler.postDelayed({ if (current.isActive) then() }, AFTER_TAKEOFF_SETTLE_MS)
            return
        }
        if (SystemClock.elapsedRealtime() - since > TAKEOFF_TIMEOUT_MS) return abort(tr("The drone did not take off within ${TAKEOFF_TIMEOUT_MS / 1000} s.", "Dron nie wystartował w ${TAKEOFF_TIMEOUT_MS / 1000} s."))
        handler.postDelayed({ waitAirborne(since, then) }, 200)
    }

    private fun enableVirtualStick(then: () -> Unit) {
        VirtualStickManager.getInstance().enableVirtualStick(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() {
                VirtualStickManager.getInstance().setVirtualStickAdvancedModeEnabled(true)
                virtualStickOn = true
                Log.i(TAG, "Virtual Stick enabled")
                handler.post { if (current.isActive) then() }
            }

            override fun onFailure(error: IDJIError) =
                abort(tr("Could not take control: ", "Nie udało się przejąć sterowania: ") + "${error.errorCode()} ${error.description() ?: ""}")
        })
    }

    /** Zero predkosci i oddanie sterowania pilotowi. [then] po oddaniu (albo od razu, gdy nie mielismy). */
    private fun releaseControl(then: () -> Unit = {}) {
        if (!virtualStickOn) return then()
        axes?.let { send(it, VelocityCommand(0.0, 0.0, 0.0, TelemetryMonitor.latest().yaw ?: 0.0)) }
        virtualStickOn = false
        VirtualStickManager.getInstance().setVirtualStickAdvancedModeEnabled(false)
        VirtualStickManager.getInstance().disableVirtualStick(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() { Log.i(TAG, "Virtual Stick disabled"); then() }
            override fun onFailure(error: IDJIError) { Log.e(TAG, "Disable VS failed: $error"); then() }
        })
    }

    private fun stopLoop() = handler.removeCallbacksAndMessages(null)

    private fun send(axes: StickAxes, cmd: VelocityCommand) {
        val (pitch, roll) = axes.toPitchRoll(cmd.north, cmd.east)
        sendRaw(pitch, roll, cmd.up, cmd.yaw)
    }

    private fun sendRaw(pitch: Double, roll: Double, up: Double, yaw: Double) {
        VirtualStickManager.getInstance().sendVirtualStickAdvancedParam(VirtualStickFlightControlParam().apply {
            this.pitch = pitch
            this.roll = roll
            this.yaw = MissionController.normalizeYaw(yaw)
            verticalThrottle = up
            verticalControlMode = VerticalControlMode.VELOCITY
            rollPitchControlMode = RollPitchControlMode.VELOCITY
            yawControlMode = YawControlMode.ANGLE
            rollPitchCoordinateSystem = FlightCoordinateSystem.GROUND
        })
    }

    /**
     * Aparat w tryb pojedynczych zdjec. Nowsze drony (m.in. Mini 3) uzywaja KeyCameraFlatMode;
     * starszy KeyShootPhotoMode zwraca na nich KEY_MISS_EXECUTION_FUNCTION - wtedy tylko fallback.
     */
    private fun prepareCamera() {
        // Format 4:3 - planer liczy pokrycie dla kadru 4:3; domyslne 16:9 dawalo mniejsze pokrycie.
        KeyManager.getInstance().setValue(
            KeyTools.createKey(CameraKey.KeyPhotoCRatio), PhotoRatio.RATIO_4COLON3,
            object : CommonCallbacks.CompletionCallback {
                override fun onSuccess() { Log.i(TAG, "Photo ratio -> 4:3") }
                override fun onFailure(error: IDJIError) { Log.w(TAG, "Photo ratio failed: $error") }
            },
        )
        applyWhiteBalance(cameraSettings.whiteBalance)
        KeyManager.getInstance().setValue(
            KeyTools.createKey(CameraKey.KeyCameraFlatMode), CameraFlatMode.PHOTO_NORMAL,
            object : CommonCallbacks.CompletionCallback {
                override fun onSuccess() { Log.i(TAG, "Camera: flat mode PHOTO_NORMAL") }
                override fun onFailure(error: IDJIError) {
                    Log.w(TAG, "Camera flat mode failed: $error - trying ShootPhotoMode")
                    KeyManager.getInstance().setValue(
                        KeyTools.createKey(CameraKey.KeyShootPhotoMode), CameraShootPhotoMode.NORMAL,
                        object : CommonCallbacks.CompletionCallback {
                            override fun onSuccess() { Log.i(TAG, "Camera: shoot photo mode NORMAL") }
                            override fun onFailure(error: IDJIError) { Log.w(TAG, "Camera mode failed: $error") }
                        },
                    )
                }
            },
        )
        // Diagnostyka karty: bez niej zdjecia sie nie zapisza (blad aparatu w trakcie misji).
        val km = KeyManager.getInstance()
        val inserted = km.getValue(KeyTools.createKey(CameraKey.KeyCameraSDCardInserted))
        val available = km.getValue(KeyTools.createKey(CameraKey.KeySDCardAvailablePhotoCount))
        val full = km.getValue(KeyTools.createKey(CameraKey.KeySDCardFull))
        val notAllowed = km.getValue(KeyTools.createKey(CameraKey.KeyShootPhotoNotAllowed))
        val flatMode = km.getValue(KeyTools.createKey(CameraKey.KeyCameraFlatMode))
        Log.i(TAG, "SD card: inserted=$inserted availablePhotos=$available full=$full; shootNotAllowed=$notAllowed flatMode=$flatMode")
        if (inserted == false) setStatus(current.copy(text = tr("Warning: no microSD card – photos will not be saved.", "Uwaga: brak karty microSD – zdjęcia się nie zapiszą.")))
    }

    private fun perform(a: MissionAction) {
        when (a) {
            MissionAction.TakePhoto -> {
                // Blokada ekspozycji przy pierwszym zdjeciu - kamera juz patrzy na fotografowany teren.
                if (cameraSettings.lockExposure && !exposureLocked) setExposureLock(true)
                shootPhoto(retriesLeft = 1)
            }

            is MissionAction.SetGimbal -> rotateGimbal(a.pitch, retriesLeft = 2)
        }
    }

    /**
     * Obrot gimbala z weryfikacja: po [GIMBAL_CHECK_MS] odczytuje rzeczywisty kat i przy rozbieznosci
     * ponawia. (Test 2026-10-01: komenda potwierdzona, a w XMP zdjec GimbalPitchDegree = 0.)
     */
    private fun rotateGimbal(pitch: Double, retriesLeft: Int) {
        KeyManager.getInstance().performAction(
            KeyTools.createKey(GimbalKey.KeyRotateByAngle),
            GimbalAngleRotation().apply {
                setMode(GimbalAngleRotationMode.ABSOLUTE_ANGLE)
                setPitch(pitch)
                setPitchIgnored(false)
                setRollIgnored(true)
                setYawIgnored(true)
                setDuration(1.0)
                setJointReferenceUsed(false)
                setTimeout(3)
            },
            object : CommonCallbacks.CompletionCallbackWithParam<EmptyMsg> {
                override fun onSuccess(result: EmptyMsg?) {
                    Log.i(TAG, "Gimbal -> $pitch")
                    photoHandler.postDelayed({ verifyGimbal(pitch, retriesLeft) }, GIMBAL_CHECK_MS)
                }
                override fun onFailure(error: IDJIError) { Log.w(TAG, "Gimbal failed: $error") }
            },
        )
    }

    private fun verifyGimbal(target: Double, retriesLeft: Int) {
        val actual = KeyManager.getInstance().getValue(KeyTools.createKey(GimbalKey.KeyGimbalAttitude))?.pitch
        Log.i(TAG, "Gimbal check: target=$target actual=$actual")
        if (actual != null && kotlin.math.abs(actual - target) > GIMBAL_TOLERANCE_DEG && retriesLeft > 0 && current.isActive) {
            Log.w(TAG, "Gimbal not at target - retrying")
            rotateGimbal(target, retriesLeft - 1)
        }
    }

    private fun applyWhiteBalance(wb: WhiteBalance) {
        val mode = when (wb) {
            WhiteBalance.AUTO -> CameraWhiteBalanceMode.AUTO
            WhiteBalance.SUNNY -> CameraWhiteBalanceMode.SUNNY
            WhiteBalance.CLOUDY -> CameraWhiteBalanceMode.CLOUDY
        }
        KeyManager.getInstance().setValue(
            KeyTools.createKey(CameraKey.KeyWhiteBalance), CameraWhiteBalanceInfo().apply { setWhiteBalanceMode(mode) },
            object : CommonCallbacks.CompletionCallback {
                override fun onSuccess() { Log.i(TAG, "White balance -> $mode") }
                override fun onFailure(error: IDJIError) { Log.w(TAG, "White balance failed: $error") }
            },
        )
    }

    private fun setExposureLock(locked: Boolean) {
        exposureLocked = locked
        KeyManager.getInstance().setValue(
            KeyTools.createKey(CameraKey.KeyAELockEnabled), locked,
            object : CommonCallbacks.CompletionCallback {
                override fun onSuccess() { Log.i(TAG, "AE lock -> $locked") }
                override fun onFailure(error: IDJIError) { Log.w(TAG, "AE lock failed: $error") }
            },
        )
    }

    /**
     * Zdjecie z jednym ponowieniem: aparat bywa chwilowo zajety (blad -511, np. przy zawrocie),
     * wiec po [PHOTO_RETRY_MS] probujemy jeszcze raz; bledem jest dopiero druga porazka.
     */
    private fun shootPhoto(retriesLeft: Int) {
        KeyManager.getInstance().performAction(
            KeyTools.createKey(CameraKey.KeyStartShootPhoto),
            object : CommonCallbacks.CompletionCallbackWithParam<EmptyMsg> {
                override fun onSuccess(result: EmptyMsg?) = setStatus(current.copy(photosOk = current.photosOk + 1))
                override fun onFailure(error: IDJIError) {
                    Log.w(TAG, "Photo failed (retries left $retriesLeft): $error")
                    if (retriesLeft > 0 && current.isActive) {
                        photoHandler.postDelayed({ if (current.isActive) shootPhoto(retriesLeft - 1) }, PHOTO_RETRY_MS)
                    } else {
                        setStatus(current.copy(photosFailed = current.photosFailed + 1))
                    }
                }
            },
        )
    }

    /**
     * Akcja DJI z jednym komunikatem bledu. [tookEffect]: przy REQUEST_TIMEOUT dron czesto i tak wykonal
     * komende (test 2026-11-21: "anuluj powrot" -3 w trakcie ladowania) - po chwili sprawdzamy telemetrie
     * i blad pokazujemy tylko, gdy komenda faktycznie nie zadzialala.
     */
    private fun action(
        key: dji.sdk.keyvalue.key.DJIActionKeyInfo<EmptyMsg, EmptyMsg>,
        name: String,
        tookEffect: (() -> Boolean)? = null,
    ) {
        KeyManager.getInstance().performAction(
            KeyTools.createKey(key),
            object : CommonCallbacks.CompletionCallbackWithParam<EmptyMsg> {
                override fun onSuccess(result: EmptyMsg?) {
                    Log.i(TAG, "Action ok: $name")
                    if (current.notice.isNotEmpty()) setStatus(current.copy(notice = ""))
                }

                override fun onFailure(error: IDJIError) {
                    Log.e(TAG, "Action failed ($name): $error")
                    // Jeden, ostatni komunikat - wczesniej bledy dopisywaly sie do tekstu statusu.
                    val notice = tr("Failed: $name (${error.errorCode()}) – use the remote!", "Nie udało się: $name (${error.errorCode()}) – użyj pilota!")
                    if (tookEffect != null && error.errorCode() == "REQUEST_TIMEOUT") {
                        photoHandler.postDelayed({
                            if (tookEffect()) Log.i(TAG, "Action $name took effect despite timeout")
                            else setStatus(current.copy(notice = notice))
                        }, CANCEL_VERIFY_MS)
                    } else {
                        setStatus(current.copy(notice = notice))
                    }
                }
            },
        )
    }

    private fun setStatus(s: Status) {
        current = s
        status.postValue(s)
    }

    private fun phaseLabel(p: MissionPhase) = when (p) {
        MissionPhase.CLIMB -> tr("Climbing", "Wznoszenie")
        MissionPhase.TRANSIT -> tr("Transit", "Dolot")
        MissionPhase.LEG -> tr("Route", "Trasa")
        MissionPhase.HOLD -> tr("Photo at point", "Zdjęcie w punkcie")
        MissionPhase.FINISHED -> tr("Finished", "Koniec")
    }
}
