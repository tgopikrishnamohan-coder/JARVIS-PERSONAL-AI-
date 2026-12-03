package com.personal.jarvis

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.personal.jarvis.service.CallControlHelper
import com.personal.jarvis.service.JarvisAccessibilityService
import com.personal.jarvis.service.JarvisVoiceService
import com.personal.jarvis.utils.DeviceCompatibilityHelper

class MainActivity : AppCompatActivity() {

    private lateinit var tvServiceStatus: TextView
    private lateinit var btnToggleJarvis: MaterialButton
    private lateinit var tvPermStatus: TextView
    private lateinit var tvBatteryStatus: TextView
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var etSecretContact: TextInputEditText
    private lateinit var callHelper: CallControlHelper

    private val requiredPermissions: Array<String>
        get() {
            val list = mutableListOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.ANSWER_PHONE_CALLS
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                list.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            return list.toTypedArray()
        }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshStatusUI()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        callHelper = CallControlHelper(this)

        tvServiceStatus = findViewById(R.id.tvServiceStatus)
        btnToggleJarvis = findViewById(R.id.btnToggleJarvis)
        tvPermStatus = findViewById(R.id.tvPermStatus)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        etSecretContact = findViewById(R.id.etSecretContact)

        etSecretContact.setText(callHelper.secretPoliceContactTrigger)

        findViewById<MaterialButton>(R.id.btnGrantPermissions).setOnClickListener {
            permissionLauncher.launch(requiredPermissions)
        }

        findViewById<MaterialButton>(R.id.btnBatteryOpt).setOnClickListener {
            DeviceCompatibilityHelper.requestIgnoreBatteryOptimization(this)
        }

        findViewById<MaterialButton>(R.id.btnAutoStart).setOnClickListener {
            DeviceCompatibilityHelper.openBrandAutoStartSettings(this)
        }

        findViewById<MaterialButton>(R.id.btnAppInfo).setOnClickListener {
            DeviceCompatibilityHelper.openAppInfo(this)
        }

        findViewById<MaterialButton>(R.id.btnAccessibility).setOnClickListener {
            DeviceCompatibilityHelper.openAccessibilitySettings(this)
        }

        findViewById<MaterialButton>(R.id.btnSaveSecretContact).setOnClickListener {
            val trigger = etSecretContact.text?.toString().orEmpty().trim()
            callHelper.secretPoliceContactTrigger = trigger
            Toast.makeText(
                this,
                if (trigger.isNotEmpty()) "Saying 'call $trigger' will dial Police (112)."
                else "Secret contact trigger cleared.",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnToggleJarvis.setOnClickListener {
            if (JarvisVoiceService.isRunning) {
                stopService(Intent(this, JarvisVoiceService::class.java))
                tvServiceStatus.postDelayed({ refreshStatusUI() }, 300L)
            } else {
                if (!hasAllPermissions()) {
                    Toast.makeText(this, "Please grant all permissions first.", Toast.LENGTH_SHORT).show()
                    permissionLauncher.launch(requiredPermissions)
                    return@setOnClickListener
                }
                val serviceIntent = Intent(this, JarvisVoiceService::class.java)
                ContextCompat.startForegroundService(this, serviceIntent)
                tvServiceStatus.postDelayed({ refreshStatusUI() }, 400L)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatusUI()
    }

    private fun refreshStatusUI() {
        // 1. Background voice service state
        if (JarvisVoiceService.isRunning) {
            tvServiceStatus.text = "Status: Listening in background (\"Hey Jarvis\")"
            tvServiceStatus.setTextColor(Color.parseColor("#2E7D32"))
            btnToggleJarvis.text = "Stop Jarvis"
        } else {
            tvServiceStatus.text = "Status: Stopped"
            tvServiceStatus.setTextColor(Color.parseColor("#C62828"))
            btnToggleJarvis.text = "Start Jarvis"
        }

        // 2. Runtime permissions
        if (hasAllPermissions()) {
            tvPermStatus.text = "All permissions granted"
            tvPermStatus.setTextColor(Color.parseColor("#2E7D32"))
        } else {
            tvPermStatus.text = "Missing permissions — tap below to grant"
            tvPermStatus.setTextColor(Color.parseColor("#C62828"))
        }

        // 3. Battery optimization
        if (isIgnoringBatteryOptimizations()) {
            tvBatteryStatus.text = "Unrestricted battery enabled (${Build.MANUFACTURER})"
            tvBatteryStatus.setTextColor(Color.parseColor("#2E7D32"))
        } else {
            tvBatteryStatus.text = "Restricted — Android may sleep Jarvis in background"
            tvBatteryStatus.setTextColor(Color.parseColor("#EF6C00"))
        }

        // 4. Accessibility service
        if (isAccessibilityEnabled()) {
            tvAccessibilityStatus.text = "Jarvis WhatsApp Accessibility is ON"
            tvAccessibilityStatus.setTextColor(Color.parseColor("#2E7D32"))
        } else {
            tvAccessibilityStatus.text = "Accessibility is OFF (required for auto-send)"
            tvAccessibilityStatus.setTextColor(Color.parseColor("#EF6C00"))
        }
    }

    private fun hasAllPermissions(): Boolean = requiredPermissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val expectedComponent = ComponentName(this, JarvisAccessibilityService::class.java)
        val fullFlat = expectedComponent.flattenToString()
        val shortFlat = expectedComponent.flattenToShortString()

        return enabledServices.split(':').any {
            it.equals(fullFlat, ignoreCase = true) || it.equals(shortFlat, ignoreCase = true)
        }
    }
}
