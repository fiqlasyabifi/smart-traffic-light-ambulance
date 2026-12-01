package com.example.smarttrafficlight

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.smarttrafficlight.navigation.AppNavigation
import com.google.firebase.database.FirebaseDatabase
import com.example.smarttrafficlight.ui.theme.SmartTrafficLightTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Antrean offline: tulisan (mis. checkpoint) disimpan di perangkat dan
        // dikirim otomatis saat koneksi pulih. Harus dipanggil sebelum
        // FirebaseDatabase dipakai; bila sudah terlanjur dipakai, lewati saja.
        try {
            FirebaseDatabase.getInstance().setPersistenceEnabled(true)
        } catch (_: Exception) {
        }

        enableEdgeToEdge()

        setContent {
            SmartTrafficLightTheme {
                AppNavigation()
            }
        }
    }
}