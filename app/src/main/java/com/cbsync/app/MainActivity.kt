package com.cbsync.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.cbsync.app.service.RideService
import com.cbsync.app.ui.DebugScreen

class MainActivity : ComponentActivity() {
    private var service by mutableStateOf<RideService?>(null)
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? RideService.LocalBinder)?.service
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    private fun hasBlePermissions(): Boolean {
        val scan = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED
        val connect = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        return scan && connect
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                DebugScreen(service = service)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!bound) {
            val intent = Intent(this, RideService::class.java)
            bound = bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }
        // Start the foreground service only after BLE runtime permissions exist (Android 14
        // connectedDevice FGS prerequisite). Binding alone keeps the UI connected beforehand.
        if (hasBlePermissions()) {
            ContextCompat.startForegroundService(this, Intent(this, RideService::class.java))
        }
    }

    override fun onStop() {
        if (bound) {
            unbindService(connection)
            bound = false
        }
        super.onStop()
    }
}
