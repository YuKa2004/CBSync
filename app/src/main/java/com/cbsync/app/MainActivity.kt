package com.cbsync.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.cbsync.app.service.RideService
import com.cbsync.app.ui.BlocklistScreen
import com.cbsync.app.ui.CBSyncTheme
import com.cbsync.app.ui.DebugScreen
import com.cbsync.app.ui.RideScreen
import com.cbsync.app.ui.SettingsScreen
import com.cbsync.app.ui.hasBlePermissions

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!bound) {
            val intent = Intent(this, RideService::class.java)
            bound = bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }
        setContent {
            CBSyncTheme {
                var tab by rememberSaveable { mutableStateOf(0) }
                var showDeveloper by rememberSaveable { mutableStateOf(false) }
                if (showDeveloper) {
                    DebugScreen(service = service, onBack = { showDeveloper = false })
                } else {
                    Scaffold(
                        modifier = Modifier.fillMaxSize(),
                        bottomBar = {
                            NavigationBar {
                                NavigationBarItem(
                                    selected = tab == 0,
                                    onClick = { tab = 0 },
                                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                                    label = { Text("Ride") },
                                )
                                NavigationBarItem(
                                    selected = tab == 1,
                                    onClick = { tab = 1 },
                                    icon = {
                                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = null)
                                    },
                                    label = { Text("Blocklist") },
                                )
                                NavigationBarItem(
                                    selected = tab == 2,
                                    onClick = { tab = 2 },
                                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                                    label = { Text("Settings") },
                                )
                            }
                        },
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                        ) {
                            when (tab) {
                                0 -> RideScreen(service = service)
                                1 -> BlocklistScreen(service = service)
                                else -> SettingsScreen(
                                    service = service,
                                    onOpenDeveloper = { showDeveloper = true },
                                )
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
        if (hasBlePermissions(this)) {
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
