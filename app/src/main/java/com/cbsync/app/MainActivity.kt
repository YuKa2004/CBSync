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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.cbsync.app.service.RideService
import com.cbsync.app.ui.BlocklistScreen
import com.cbsync.app.ui.DebugScreen
import com.cbsync.app.ui.SettingsScreen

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
        if (!bound) {
            val intent = Intent(this, RideService::class.java)
            bound = bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }
        setContent {
            MaterialTheme {
                var tab by rememberSaveable { mutableStateOf(0) }
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .systemBarsPadding(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (tab == 0) {
                                Button(
                                    onClick = { tab = 0 },
                                    modifier = Modifier.weight(1f),
                                ) { Text("Debug") }
                            } else {
                                OutlinedButton(
                                    onClick = { tab = 0 },
                                    modifier = Modifier.weight(1f),
                                ) { Text("Debug") }
                            }
                            if (tab == 1) {
                                Button(
                                    onClick = { tab = 1 },
                                    modifier = Modifier.weight(1f),
                                ) { Text("Settings") }
                            } else {
                                OutlinedButton(
                                    onClick = { tab = 1 },
                                    modifier = Modifier.weight(1f),
                                ) { Text("Settings") }
                            }
                            if (tab == 2) {
                                Button(
                                    onClick = { tab = 2 },
                                    modifier = Modifier.weight(1f),
                                ) { Text("Blocklist") }
                            } else {
                                OutlinedButton(
                                    onClick = { tab = 2 },
                                    modifier = Modifier.weight(1f),
                                ) { Text("Blocklist") }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            when (tab) {
                                0 -> DebugScreen(service = service)
                                1 -> SettingsScreen(service = service)
                                else -> BlocklistScreen(service = service)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Start the foreground service only after BLE runtime permissions exist (Android 14
        // connectedDevice FGS prerequisite). Binding alone keeps the UI connected beforehand.
        if (hasBlePermissions()) {
            ContextCompat.startForegroundService(this, Intent(this, RideService::class.java))
        }
    }

    override fun onDestroy() {
        if (bound) {
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }
}
