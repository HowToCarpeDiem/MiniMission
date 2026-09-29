package com.dronemini3.minimission

import android.content.Intent
import android.os.Bundle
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
        SimulatorControl.status.observe(this) { binding.tvSimStatus.text = it }

        binding.btnSimStart.setOnClickListener {
            if (ConnectionState.aircraftConnected.value == true) SimulatorControl.start()
            else Toast.makeText(this, R.string.sim_needs_drone, Toast.LENGTH_SHORT).show()
        }
        binding.btnSimStop.setOnClickListener { SimulatorControl.stop() }
        binding.btnOpenPlanner.setOnClickListener { startActivity(Intent(this, PlannerActivity::class.java)) }
    }
}
