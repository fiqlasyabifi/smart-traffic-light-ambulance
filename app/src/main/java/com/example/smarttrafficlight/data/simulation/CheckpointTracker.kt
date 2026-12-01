package com.example.smarttrafficlight.data.simulation

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Satu catatan checkpoint (default tiap 5 meter).
 *
 * Definisi waktu (semua detik, dari jam monotonic perangkat, bukan jam kalender):
 * - movingDeltaSeconds : waktu BERGERAK sejak checkpoint sebelumnya.
 * - waitingDeltaSeconds: waktu MENUNGGU/berhenti sejak checkpoint sebelumnya.
 * - deltaSeconds       : movingDelta + waitingDelta (interval waktu nyata).
 * - cumulativeSeconds  : waktu nyata kumulatif sejak simulasi mulai.
 *
 * Kecepatan saat bergerak hanya bermakna dari movingDeltaSeconds,
 * sehingga checkpoint yang melintasi periode berhenti
 * (includesWait = true) TIDAK dianggap melanggar kecepatan konstan.
 */
data class Checkpoint(
    val index: Int,
    val distanceStartMeters: Double,
    val distanceEndMeters: Double,
    val movingDeltaSeconds: Double,
    val waitingDeltaSeconds: Double,
    val cumulativeMovingSeconds: Double,
    val cumulativeSeconds: Double,
    val idealDeltaSeconds: Double
) {
    val deltaSeconds: Double
        get() = movingDeltaSeconds + waitingDeltaSeconds

    /** Selisih waktu bergerak terhadap waktu ideal (positif = lebih lambat). */
    val movingDeviationSeconds: Double
        get() = movingDeltaSeconds - idealDeltaSeconds

    val includesWait: Boolean
        get() = waitingDeltaSeconds > 1e-9

    /** Kecepatan saat bergerak pada segmen ini (km/jam). */
    val movingSpeedKmh: Double
        get() = if (movingDeltaSeconds > 0.0) {
            (distanceEndMeters - distanceStartMeters) /
                    movingDeltaSeconds * 3.6
        } else 0.0

    /** ID deterministik: mengirim ulang (retry) menimpa data yang sama. */
    val id: String
        get() = "cp_" + index.toString().padStart(5, '0')
}

/**
 * Mendeteksi setiap kelipatan [intervalMeters] yang dilewati.
 *
 * Karena kecepatan konstan, waktu melewati checkpoint ke-k dihitung
 * ANALITIS (k * interval / kecepatan), bukan dari ketukan timer,
 * sehingga tidak ada checkpoint yang terlewat atau ganda walaupun
 * satu ketukan UI melompati beberapa checkpoint.
 *
 * Syarat pemakaian: panggil [advance] setiap ada perubahan antara
 * bergerak <-> menunggu (agar waktu tunggu masuk segmen yang benar).
 */
class CheckpointTracker(
    private val totalDistanceMeters: Double,
    private val intervalMeters: Double = CHECKPOINT_INTERVAL_METERS,
    private val speedMps: Double = AMBULANCE_TARGET_SPEED_MPS
) {
    private var lastIndex = 0
    private var lastWaitingSeconds = 0.0
    private var lastCumulativeMoving = 0.0
    private var lastCumulativeWall = 0.0

    val emittedCount: Int get() = lastIndex

    /** Jumlah checkpoint penuh yang ada pada jalur ini. */
    val totalCheckpoints: Int
        get() = floor(totalDistanceMeters / intervalMeters + 1e-9).toInt()

    /**
     * @param movingSeconds  total waktu bergerak sejauh ini
     * @param waitingSeconds total waktu menunggu sejauh ini
     */
    fun advance(
        movingSeconds: Double,
        waitingSeconds: Double
    ): List<Checkpoint> {

        val distance = (movingSeconds * speedMps)
            .coerceAtMost(totalDistanceMeters)

        val reachable = floor(distance / intervalMeters + 1e-9).toInt()
            .coerceAtMost(totalCheckpoints)

        val result = mutableListOf<Checkpoint>()

        while (lastIndex < reachable) {
            val index = lastIndex + 1

            val crossingMoving = index * intervalMeters / speedMps

            // Waktu tunggu yang terjadi sebelum titik ini terlewati.
            val waitingAtCrossing = waitingSeconds

            val movingDelta = crossingMoving - lastCumulativeMoving
            val waitingDelta = (waitingAtCrossing - lastWaitingSeconds)
                .coerceAtLeast(0.0)

            val cumulativeWall = crossingMoving + waitingAtCrossing

            result += Checkpoint(
                index = index,
                distanceStartMeters = (index - 1) * intervalMeters,
                distanceEndMeters = index * intervalMeters,
                movingDeltaSeconds = movingDelta,
                waitingDeltaSeconds = waitingDelta,
                cumulativeMovingSeconds = crossingMoving,
                cumulativeSeconds = cumulativeWall,
                idealDeltaSeconds = intervalMeters / speedMps
            )

            lastIndex = index
            lastWaitingSeconds = waitingAtCrossing
            lastCumulativeMoving = crossingMoving
            lastCumulativeWall = cumulativeWall
        }

        return result
    }
}

/** Pembulatan tampilan 2 desimal, tanpa bergantung locale. */
fun Double.round2(): Double = (this * 100.0).roundToInt() / 100.0
