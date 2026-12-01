package com.example.smarttrafficlight.data.simulation

import com.example.smarttrafficlight.data.firebase.TrafficMapConfig
import com.example.smarttrafficlight.data.firebase.GeoCoordinateConfig
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val EARTH_RADIUS_METERS = 6_371_000.0

/**
 * Koordinat GPS virtual ambulans.
 * Menggunakan sistem koordinat WGS84.
 */
data class VirtualGpsCoordinate(
    val latitude: Double,
    val longitude: Double
)

/** Kecepatan target ambulans pada simulasi: tetap 40 km/jam. */
const val AMBULANCE_TARGET_SPEED_KMH = 40.0

/** 40 / 3,6 = 11,111... m/dtk. */
const val AMBULANCE_TARGET_SPEED_MPS = AMBULANCE_TARGET_SPEED_KMH / 3.6

/** Jarak antar checkpoint pencatatan waktu. */
const val CHECKPOINT_INTERVAL_METERS = 5.0

/** Waktu ideal per checkpoint 5 m pada 40 km/jam = 0,45 detik. */
const val IDEAL_CHECKPOINT_SECONDS =
    CHECKPOINT_INTERVAL_METERS / AMBULANCE_TARGET_SPEED_MPS

/**
 * Status posisi ambulans pada satu waktu simulasi.
 *
 * Satuan:
 * - elapsedSeconds   : waktu berjalan total (bergerak + menunggu), detik
 * - movingSeconds    : waktu saat ambulans benar-benar bergerak, detik
 * - waitingSeconds   : waktu saat ambulans berhenti/menunggu, detik
 * - speedMetersPerSecond       : kecepatan AKTUAL saat ini (0 saat menunggu)
 * - targetSpeedMetersPerSecond : kecepatan TARGET (tetap 40 km/jam)
 */
data class VirtualGpsState(
    val latitude: Double,
    val longitude: Double,
    val distanceTravelledMeters: Double,
    val distanceRemainingMeters: Double,
    val elapsedSeconds: Double,
    val progress: Double,
    val speedMetersPerSecond: Double,
    val status: String,
    val movingSeconds: Double = elapsedSeconds,
    val waitingSeconds: Double = 0.0,
    val targetSpeedMetersPerSecond: Double = AMBULANCE_TARGET_SPEED_MPS
) {
    val speedKmh: Double get() = speedMetersPerSecond * 3.6
    val targetSpeedKmh: Double get() = targetSpeedMetersPerSecond * 3.6
}

/**
 * Mesin simulasi GPS virtual dengan kecepatan KONSTAN 40 km/jam.
 *
 * Posisi dihitung dari WAKTU BERGERAK (movingMillis), bukan dari
 * waktu kalender. Waktu menunggu tidak menggeser posisi.
 * Durasi ideal = jarak / (40 / 3,6).
 */
class VirtualGpsSimulator private constructor(
    private val route: List<VirtualGpsCoordinate>
) {

    private val geometry = RouteGeometry(route)

    val initialDistanceMeters: Double
        get() = geometry.totalDistanceMeters

    /** Kecepatan target tetap: 11,111... m/dtk. */
    val speedMetersPerSecond: Double
        get() = AMBULANCE_TARGET_SPEED_MPS

    /** Durasi ideal tanpa berhenti: jarak / kecepatan. */
    val idealDurationSeconds: Double
        get() = initialDistanceMeters / AMBULANCE_TARGET_SPEED_MPS

    /**
     * @param movingMillis  total waktu bergerak (monotonic)
     * @param waitingMillis total waktu menunggu (monotonic)
     * @param isWaiting     true bila saat ini berhenti/menunggu
     */
    fun positionAt(
        movingMillis: Long,
        waitingMillis: Long = 0L,
        isWaiting: Boolean = false
    ): VirtualGpsState {

        val movingSeconds = (movingMillis.coerceAtLeast(0L)) / 1000.0
        val waitingSeconds = (waitingMillis.coerceAtLeast(0L)) / 1000.0

        val total = geometry.totalDistanceMeters

        val distanceTravelled = (
                movingSeconds * AMBULANCE_TARGET_SPEED_MPS
                ).coerceIn(0.0, total)

        val arrived = distanceTravelled >= total - 1e-9
        val distanceRemaining = (total - distanceTravelled).coerceAtLeast(0.0)
        val progress = (distanceTravelled / total).coerceIn(0.0, 1.0)

        val coordinate = geometry.coordinateAtDistance(distanceTravelled)

        val status = when {
            arrived -> "ARRIVED"
            isWaiting -> "WAITING"
            movingMillis <= 0L && waitingMillis <= 0L -> "STARTED"
            else -> "MOVING"
        }

        return VirtualGpsState(
            latitude = coordinate.latitude,
            longitude = coordinate.longitude,
            distanceTravelledMeters = distanceTravelled,
            distanceRemainingMeters = distanceRemaining,
            elapsedSeconds = movingSeconds + waitingSeconds,
            progress = progress,
            speedMetersPerSecond =
                if (arrived || isWaiting) 0.0 else AMBULANCE_TARGET_SPEED_MPS,
            status = status,
            movingSeconds = movingSeconds,
            waitingSeconds = waitingSeconds,
            targetSpeedMetersPerSecond = AMBULANCE_TARGET_SPEED_MPS
        )
    }

    /** Waktu bergerak (ms) agar ambulans tepat tiba. */
    val arrivalMovingMillis: Long
        get() = Math.ceil(idealDurationSeconds * 1000.0).toLong()

    companion object {

        /**
         * Membuat simulasi dari TL yang dipilih.
         * Durasi TIDAK lagi menjadi input: ditentukan oleh jarak pada 40 km/jam.
         */
        fun forTrafficLight(
            config: TrafficMapConfig,
            trafficLightId: String,
            initialDistanceMeters: Double
        ): VirtualGpsSimulator {

            require(initialDistanceMeters > 0.0) {
                "Jarak awal harus lebih dari nol."
            }

            require(initialDistanceMeters.isFinite()) {
                "Jarak awal tidak valid."
            }

            val trafficLight = config.trafficLights[trafficLightId]
                ?: throw IllegalArgumentException(
                    "Traffic light $trafficLightId tidak ditemukan."
                )

            require(trafficLight.enabled) {
                "Traffic light $trafficLightId tidak aktif."
            }

            val target = config.approachReferencePoints[trafficLight.approach]
                ?: throw IllegalArgumentException(
                    "Titik pendekatan ${trafficLight.approach} tidak ditemukan."
                )

            val destination = VirtualGpsCoordinate(
                latitude = target.latitude,
                longitude = target.longitude
            )

            val startingPoint = calculateStartingPoint(
                destination = destination,
                approach = trafficLight.approach,
                distanceMeters = initialDistanceMeters
            )

            return VirtualGpsSimulator(listOf(startingPoint, destination))
        }

        /** Simulasi dari jalur polyline (urutan: awal -> tujuan). */
        fun fromRoute(
            routePoints: List<VirtualGpsCoordinate>
        ): VirtualGpsSimulator = VirtualGpsSimulator(routePoints)

        /**
         * Menghitung posisi awal ambulans di luar
         * persimpangan sesuai arah pendekatan.
         */
        private fun calculateStartingPoint(
            destination: VirtualGpsCoordinate,
            approach: String,
            distanceMeters: Double
        ): VirtualGpsCoordinate {

            val angularDistance =
                distanceMeters / EARTH_RADIUS_METERS

            val latitudeOffset =
                Math.toDegrees(angularDistance)

            val longitudeOffset =
                Math.toDegrees(
                    angularDistance /
                            cos(Math.toRadians(destination.latitude))
                )

            return when (approach.lowercase()) {

                // Ambulans datang dari utara menuju selatan.
                "north" -> VirtualGpsCoordinate(
                    latitude = destination.latitude + latitudeOffset,
                    longitude = destination.longitude
                )

                // Ambulans datang dari selatan menuju utara.
                "south" -> VirtualGpsCoordinate(
                    latitude = destination.latitude - latitudeOffset,
                    longitude = destination.longitude
                )

                // Ambulans datang dari barat menuju timur.
                "west" -> VirtualGpsCoordinate(
                    latitude = destination.latitude,
                    longitude = destination.longitude - longitudeOffset
                )

                // Ambulans datang dari timur menuju barat.
                "east" -> VirtualGpsCoordinate(
                    latitude = destination.latitude,
                    longitude = destination.longitude + longitudeOffset
                )

                else -> throw IllegalArgumentException(
                    "Arah pendekatan tidak dikenal: $approach"
                )
            }
        }
    }
}

/**
 * Perhitungan geometri jalur menggunakan polyline.
 *
 * Setiap dua titik berurutan membentuk satu segmen.
 * Dengan demikian, jalur dapat memiliki banyak belokan.
 */
private class RouteGeometry(
    private val points: List<VirtualGpsCoordinate>
) {

    private val segmentLengths: List<Double>

    val totalDistanceMeters: Double

    init {

        require(points.size >= 2) {
            "Jalur harus memiliki minimal dua titik koordinat."
        }

        points.forEach { point ->

            require(point.latitude.isFinite() &&
                    point.longitude.isFinite()
            ) {
                "Koordinat jalur harus berupa angka valid."
            }

            require(point.latitude in -90.0..90.0) {
                "Latitude di luar rentang."
            }

            require(point.longitude in -180.0..180.0) {
                "Longitude di luar rentang."
            }
        }

        segmentLengths = points.zipWithNext { start, end ->
            distanceBetween(start, end)
        }

        totalDistanceMeters = segmentLengths.sum()

        require(totalDistanceMeters > 0.0) {
            "Jalur tidak boleh memiliki panjang nol."
        }
    }

    /**
     * Menghasilkan koordinat berdasarkan jarak tempuh
     * dari titik awal jalur.
     */
    fun coordinateAtDistance(
        distanceMeters: Double
    ): VirtualGpsCoordinate {

        if (distanceMeters <= 0.0) {
            return points.first()
        }

        if (distanceMeters >= totalDistanceMeters) {
            return points.last()
        }

        var remainingDistance = distanceMeters

        for (index in segmentLengths.indices) {

            val segmentLength = segmentLengths[index]

            if (remainingDistance <= segmentLength) {

                val start = points[index]
                val end = points[index + 1]

                val fraction = (
                        remainingDistance / segmentLength
                        ).coerceIn(0.0, 1.0)

                return VirtualGpsCoordinate(
                    latitude = start.latitude +
                            (end.latitude - start.latitude) * fraction,

                    longitude = start.longitude +
                            (end.longitude - start.longitude) * fraction
                )
            }

            remainingDistance -= segmentLength
        }

        return points.last()
    }
}

/**
 * Menghitung jarak dua koordinat GPS menggunakan Haversine.
 */
fun distanceBetween(
    first: VirtualGpsCoordinate,
    second: VirtualGpsCoordinate
): Double {

    val latitude1 = Math.toRadians(first.latitude)
    val latitude2 = Math.toRadians(second.latitude)

    val deltaLatitude = Math.toRadians(
        second.latitude - first.latitude
    )

    val deltaLongitude = Math.toRadians(
        second.longitude - first.longitude
    )

    val a =
        sin(deltaLatitude / 2.0).pow(2.0) +
                cos(latitude1) *
                cos(latitude2) *
                sin(deltaLongitude / 2.0).pow(2.0)

    val centralAngle = 2.0 * asin(
        sqrt(a.coerceIn(0.0, 1.0))
    )

    return EARTH_RADIUS_METERS * centralAngle
}