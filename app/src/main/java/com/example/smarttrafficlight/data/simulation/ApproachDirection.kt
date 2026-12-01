package com.example.smarttrafficlight.data.simulation

/**
 * Arah kedatangan ambulans untuk tampilan dan Firebase.
 *
 * Nilai konfigurasi (map_config) tetap memakai bahasa Inggris
 * (north/south/east/west); nilai yang dikirim ke Firebase untuk
 * `approach_direction` memakai Utara/Selatan/Timur/Barat.
 *
 * Pemetaan arah -> lampu tetap dibaca dari map_config
 * (trafficLights[TLx].approach), bukan ditebak di aplikasi, agar sama
 * dengan dashboard dan backend.
 */
fun approachDirectionLabel(approach: String?): String =
    when (approach?.trim()?.lowercase()) {
        "north" -> "Utara"
        "south" -> "Selatan"
        "east" -> "Timur"
        "west" -> "Barat"
        else -> "Tidak diketahui"
    }
