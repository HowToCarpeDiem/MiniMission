package com.dronemini3.minimission

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.dronemini3.minimission.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()

        ConnectionState.registered.observe(this) { ok ->
            binding.tvSdkRegistration.text = getString(
                if (ok) R.string.status_sdk_registered else R.string.status_sdk_failed
            )
        }

        ConnectionState.rcConnected.observe(this) { connected ->
            binding.tvRcConnection.text = getString(
                if (connected) R.string.status_rc_connected else R.string.status_rc_disconnected
            )
        }

        val updateAircraft = {
            binding.tvAircraftConnection.text =
                if (ConnectionState.aircraftConnected.value == true)
                    getString(R.string.status_aircraft_connected, ConnectionState.productType.value ?: "?")
                else getString(R.string.status_aircraft_disconnected)
        }
        ConnectionState.aircraftConnected.observe(this) { updateAircraft() }
        ConnectionState.productType.observe(this) { updateAircraft() }

        TelemetryMonitor.live.observe(this) { binding.tvTelemetry.text = it.format() }
        SimulatorControl.relabel()
        SimulatorControl.status.observe(this) { binding.tvSimStatus.text = it }

        binding.btnSimStart.setOnClickListener {
            if (ConnectionState.aircraftConnected.value == true) SimulatorControl.start(fallback = phoneLocation())
            else Toast.makeText(this, R.string.sim_needs_drone, Toast.LENGTH_SHORT).show()
        }
        binding.btnSimStop.setOnClickListener { SimulatorControl.stop() }
        binding.btnLanguage.text = LanguageSwitch.buttonLabel()
        binding.btnLanguage.setOnClickListener { LanguageSwitch.toggle() }
        binding.btnOpenPlanner.setOnClickListener { startActivity(Intent(this, PlannerActivity::class.java)) }
        binding.btnOpenMedia.setOnClickListener { startActivity(Intent(this, MediaActivity::class.java)) }

        // Test osi Virtual Stick - tylko w symulatorze; bez niego misje sa zablokowane.
        binding.btnAxisTest.setOnClickListener {
            if (ConnectionState.aircraftConnected.value != true) {
                Toast.makeText(this, R.string.sim_needs_drone, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setMessage(R.string.axis_test_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ -> MissionRunner.runAxisTest() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        binding.btnRunnerStop.setOnClickListener { MissionRunner.stop() }
        val updateRunner = {
            val s = MissionRunner.status.value
            val axes = MissionRunner.axesLive.value
            val axesText = axes?.let { getString(R.string.axis_ok, it.describe()) } ?: getString(R.string.axis_none)
            // Ostrzezenia DJI (to samo, co DJI Fly pokazuje na zolto/czerwono) + komunikaty o strefach GEO.
            val health = AircraftHealth.items.value.orEmpty().map { "⚠ ${it.title}" } +
                AircraftHealth.flySafe.value.orEmpty().map { "⚠ $it" }
            val healthText = if (health.isEmpty()) getString(R.string.health_ok) else health.joinToString("\n")
            val runnerText = if (s == null || s.text.isEmpty()) "" else "\n${s.text}"
            binding.tvRunner.text = "$axesText\n$healthText$runnerText"
            binding.btnRunnerStop.visibility = if (s?.isActive == true) View.VISIBLE else View.GONE
        }
        MissionRunner.status.observe(this) { updateRunner() }
        AircraftHealth.items.observe(this) { updateRunner() }
        AircraftHealth.flySafe.observe(this) { updateRunner() }
        // Test osi uruchomiony z tego ekranu - przy wyjsciu z aplikacji zatrzymujemy go (dron wisi).
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                val s = MissionRunner.status.value
                if (!isChangingConfigurations && s?.isActive == true && s.state == MissionRunner.State.AXIS_TEST) {
                    MissionRunner.stop(getString(R.string.flight_stopped_background))
                }
            }
        })
        MissionRunner.axesLive.observe(this) { updateRunner() }
    }

    /** Ostatnia znana pozycja telefonu (gdy dron nie ma GPS, symulator startuje tutaj, a nie w Warszawie). */
    @SuppressLint("MissingPermission")
    private fun phoneLocation(): Pair<Double, Double>? {
        val granted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        if (!granted) return null
        val lm = getSystemService(LocationManager::class.java) ?: return null
        return lm.getProviders(true)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.let { it.latitude to it.longitude }
    }
}
