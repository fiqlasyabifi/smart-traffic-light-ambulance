package com.example.smarttrafficlight.data.firebase

import com.example.smarttrafficlight.data.simulation.AMBULANCE_TARGET_SPEED_KMH
import com.example.smarttrafficlight.data.simulation.AMBULANCE_TARGET_SPEED_MPS
import com.example.smarttrafficlight.data.simulation.CHECKPOINT_INTERVAL_METERS
import com.example.smarttrafficlight.data.simulation.Checkpoint
import com.example.smarttrafficlight.data.simulation.VirtualGpsState
import com.example.smarttrafficlight.data.simulation.round2
import com.example.smarttrafficlight.feature.setup.SimulationSetup
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener

/** Data identitas sesi yang ikut tersimpan bersama sesi ambulans. */
data class SessionIdentity(
    val account: AmbulanceAccount,
    val approachDirection: String,
    val controllerGroup: String
)

/**
 * Repository sesi ambulans.
 *
 * Struktur (fondasi lama dipertahankan, field baru ditambahkan):
 *   ambulance/sessions/{uid}/simulation
 *   ambulance/sessions/{uid}/live
 *   ambulance/sessions/{uid}/checkpoints/{cp_00001 ...}   (BARU, usulan)
 *
 * {uid} selalu UID akun Firebase yang sedang login, sehingga tiga akun
 * ambulans menulis ke tiga sesi yang terpisah.
 *
 * Aturan satu sesi aktif per akun: memulai sesi baru MENGGANTIKAN sesi
 * sebelumnya secara atomik (simulation, live, dan checkpoints lama ditulis
 * ulang/dihapus dalam satu updateChildren). UI wajib meminta konfirmasi
 * lewat [readSessionStatus] sebelum menggantikan sesi berstatus "running".
 */
class AmbulanceSimulationRepository(
    private val database: FirebaseDatabase = FirebaseDatabase.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {

    private fun sessionReference(): DatabaseReference? {
        val uid = auth.currentUser?.uid ?: return null
        return database.getReference("ambulance").child("sessions").child(uid)
    }

    /** Membaca status sesi sebelumnya (null = belum ada sesi). */
    fun readSessionStatus(onResult: (status: String?, error: String?) -> Unit) {
        val ref = sessionReference()
        if (ref == null) {
            onResult(null, "Pengguna belum login.")
            return
        }
        ref.child("simulation").child("status").get()
            .addOnSuccessListener { onResult(it.getValue(String::class.java), null) }
            .addOnFailureListener {
                onResult(null, it.localizedMessage ?: "Gagal membaca sesi.")
            }
    }

    /** Memulai sesi: menggantikan sesi lama (atomik) lalu memasang onDisconnect. */
    fun startSession(
        setup: SimulationSetup,
        identity: SessionIdentity,
        idealDurationSeconds: Double,
        initialState: VirtualGpsState,
        onComplete: (Boolean, String?) -> Unit
    ) {
        val ref = sessionReference()
        if (ref == null) {
            onComplete(false, "Pengguna belum login ke Firebase.")
            return
        }
        if (auth.currentUser?.uid != identity.account.uid) {
            onComplete(false, "Akun tidak cocok dengan identitas sesi.")
            return
        }

        val simulation = mapOf<String, Any>(
            "ambulance_id" to identity.account.ambulanceId,
            "ambulance_name" to identity.account.ambulanceName,
            "role" to identity.account.role,
            "patient_type" to setup.patientType.firebaseValue,
            "approach_direction" to identity.approachDirection,
            "target_traffic_light" to setup.trafficLight,
            "display_group" to setup.trafficGroup,
            "controller_group" to identity.controllerGroup,
            "initial_distance_m" to setup.initialDistance,
            "target_speed_kmh" to AMBULANCE_TARGET_SPEED_KMH,
            "target_speed_mps" to AMBULANCE_TARGET_SPEED_MPS,
            "duration_seconds" to idealDurationSeconds,
            "ideal_duration_seconds" to idealDurationSeconds,
            "checkpoint_interval_m" to CHECKPOINT_INTERVAL_METERS,
            "update_interval_seconds" to setup.markerIntervalSeconds.toDouble(),
            "status" to "running",
            "started_at" to ServerValue.TIMESTAMP
        )

        val updates = HashMap<String, Any?>()
        updates["simulation"] = simulation
        updates["live"] = liveData(initialState, setup.trafficLight, identity)
        updates["checkpoints"] = null // sesi lama diganti: checkpoint lama dihapus

        ref.updateChildren(updates)
            .addOnSuccessListener {
                armOnDisconnect(ref)
                onComplete(true, null)
            }
            .addOnFailureListener {
                onComplete(false, it.localizedMessage ?: "Gagal memulai sesi.")
            }
    }

    /** Pembaruan posisi berkala (dipanggil tanpa menunggu agar tidak memblokir simulasi). */
    fun updatePosition(
        state: VirtualGpsState,
        trafficLightId: String,
        identity: SessionIdentity,
        onComplete: (Boolean, String?) -> Unit
    ) {
        val ref = sessionReference()
        if (ref == null) {
            onComplete(false, "Pengguna belum login ke Firebase.")
            return
        }

        val updates = HashMap<String, Any?>()
        liveData(state, trafficLightId, identity).forEach { (k, v) ->
            updates["live/$k"] = v
        }
        // Menimpa penanda "failed" dari onDisconnect bila koneksi sempat putus.
        updates["simulation/status"] = "running"

        ref.updateChildren(updates)
            .addOnSuccessListener {
                armOnDisconnect(ref)
                onComplete(true, null)
            }
            .addOnFailureListener {
                onComplete(false, it.localizedMessage ?: "Gagal memperbarui posisi.")
            }
    }

    /**
     * Menulis satu checkpoint. ID deterministik (cp_00007) sehingga retry
     * hanya menimpa data yang sama dan tidak membuat duplikasi.
     */
    fun writeCheckpoint(
        checkpoint: Checkpoint,
        identity: SessionIdentity,
        patientType: String,
        onResult: (Boolean, String?) -> Unit
    ) {
        val ref = sessionReference()
        if (ref == null) {
            onResult(false, "Pengguna belum login.")
            return
        }

        val data = mapOf<String, Any>(
            "index" to checkpoint.index,
            "distance_start_m" to checkpoint.distanceStartMeters,
            "distance_end_m" to checkpoint.distanceEndMeters,
            "delta_seconds" to checkpoint.deltaSeconds.round2(),
            "moving_seconds" to checkpoint.movingDeltaSeconds.round2(),
            "waiting_seconds" to checkpoint.waitingDeltaSeconds.round2(),
            "cumulative_seconds" to checkpoint.cumulativeSeconds.round2(),
            "cumulative_moving_seconds" to checkpoint.cumulativeMovingSeconds.round2(),
            "ideal_delta_seconds" to checkpoint.idealDeltaSeconds.round2(),
            "moving_deviation_seconds" to checkpoint.movingDeviationSeconds.round2(),
            "includes_wait" to checkpoint.includesWait,
            "speed_kmh" to checkpoint.movingSpeedKmh.round2(),
            "ambulance_id" to identity.account.ambulanceId,
            "approach_direction" to identity.approachDirection,
            "patient_type" to patientType,
            // Waktu server Firebase; waktu relatif memakai jam monotonic perangkat.
            "recorded_at" to ServerValue.TIMESTAMP
        )

        ref.child("checkpoints").child(checkpoint.id).setValue(data)
            .addOnSuccessListener { onResult(true, null) }
            .addOnFailureListener {
                onResult(false, it.localizedMessage ?: "Gagal mengirim checkpoint.")
            }
    }

    /** Menyimpan status akhir (ARRIVED/CANCELLED/FINISHED/FAILED tidak tertukar). */
    fun finishSession(
        finalState: VirtualGpsState,
        onComplete: (Boolean, String?) -> Unit
    ) {
        val ref = sessionReference()
        if (ref == null) {
            onComplete(false, "Pengguna belum login ke Firebase.")
            return
        }

        val live = finalState.status.trim().uppercase()

        val simulationStatus = when (live) {
            "ARRIVED" -> "completed"
            "CANCELLED", "CANCELED" -> "cancelled"
            "FINISHED" -> "finished"
            "FAILED" -> "failed"
            "STOPPED" -> "stopped"
            else -> "finished"
        }

        val updates = mutableMapOf<String, Any>(
            "simulation/status" to simulationStatus,
            "simulation/finished_at" to ServerValue.TIMESTAMP,
            "live/latitude" to finalState.latitude,
            "live/longitude" to finalState.longitude,
            "live/distance_travelled_m" to finalState.distanceTravelledMeters,
            "live/distance_remaining_m" to finalState.distanceRemainingMeters,
            "live/elapsed_seconds" to finalState.elapsedSeconds,
            "live/moving_seconds" to finalState.movingSeconds,
            "live/waiting_seconds" to finalState.waitingSeconds,
            "live/progress" to finalState.progress,
            "live/speed_mps" to 0.0,
            "live/speed_kmh" to 0.0,
            "live/status" to live,
            "live/updated_at" to ServerValue.TIMESTAMP
        )
        if (simulationStatus == "cancelled") {
            updates["simulation/cancelled_at"] = ServerValue.TIMESTAMP
        }

        ref.updateChildren(updates)
            .addOnSuccessListener {
                ref.onDisconnect().cancel() // sesi sudah ditutup dengan benar
                onComplete(true, null)
            }
            .addOnFailureListener {
                onComplete(false, it.localizedMessage ?: "Gagal menyelesaikan sesi.")
            }
    }

    /**
     * Dipakai saat logout: bila sesi masih "running", tutup sebagai cancelled
     * agar tidak dianggap aktif oleh dashboard/backend.
     */
    fun cancelIfRunning(onDone: () -> Unit) {
        val ref = sessionReference()
        if (ref == null) {
            onDone()
            return
        }
        ref.child("simulation").child("status")
            .addListenerForSingleValueEvent(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    if (snapshot.getValue(String::class.java) == "running") {
                        val updates = mapOf<String, Any>(
                            "simulation/status" to "cancelled",
                            "simulation/cancelled_at" to ServerValue.TIMESTAMP,
                            "simulation/finished_at" to ServerValue.TIMESTAMP,
                            "live/status" to "CANCELLED",
                            "live/speed_mps" to 0.0,
                            "live/speed_kmh" to 0.0,
                            "live/updated_at" to ServerValue.TIMESTAMP
                        )
                        ref.updateChildren(updates).addOnCompleteListener {
                            ref.onDisconnect().cancel()
                            onDone()
                        }
                    } else {
                        onDone()
                    }
                }

                override fun onCancelled(error: DatabaseError) = onDone()
            })
    }

    /**
     * Jika aplikasi ditutup paksa / koneksi hilang, server menandai sesi
     * sebagai failed sehingga tidak dianggap aktif. Dipasang ulang pada
     * setiap pembaruan karena onDisconnect hanya berlaku sekali.
     */
    private fun armOnDisconnect(ref: DatabaseReference) {
        val updates = mapOf<String, Any>(
            "simulation/status" to "failed",
            "simulation/disconnect_reason" to "client_disconnected",
            "simulation/finished_at" to ServerValue.TIMESTAMP,
            "live/status" to "FAILED",
            "live/speed_mps" to 0.0,
            "live/speed_kmh" to 0.0,
            "live/updated_at" to ServerValue.TIMESTAMP
        )
        ref.onDisconnect().updateChildren(updates)
    }

    private fun liveData(
        state: VirtualGpsState,
        trafficLightId: String,
        identity: SessionIdentity
    ): Map<String, Any> = mapOf(
        "ambulance_id" to identity.account.ambulanceId,
        "target_traffic_light" to trafficLightId,
        "latitude" to state.latitude,
        "longitude" to state.longitude,
        "distance_travelled_m" to state.distanceTravelledMeters,
        "distance_remaining_m" to state.distanceRemainingMeters,
        "elapsed_seconds" to state.elapsedSeconds,
        "moving_seconds" to state.movingSeconds,
        "waiting_seconds" to state.waitingSeconds,
        "progress" to state.progress,
        // Kecepatan AKTUAL (0 saat menunggu) dan kecepatan TARGET tetap 40 km/jam.
        "speed_mps" to state.speedMetersPerSecond,
        "speed_kmh" to state.speedKmh,
        "target_speed_kmh" to state.targetSpeedKmh,
        "status" to state.status.trim().uppercase(),
        "updated_at" to ServerValue.TIMESTAMP
    )
}