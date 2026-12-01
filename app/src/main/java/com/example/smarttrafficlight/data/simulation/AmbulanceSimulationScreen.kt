package com.example.smarttrafficlight.feature.simulation

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.smarttrafficlight.data.firebase.AmbulanceAccount
import com.example.smarttrafficlight.data.firebase.AmbulanceSimulationRepository
import com.example.smarttrafficlight.data.firebase.SessionIdentity
import com.example.smarttrafficlight.data.firebase.TrafficMapConfig
import com.example.smarttrafficlight.data.simulation.AMBULANCE_TARGET_SPEED_KMH
import com.example.smarttrafficlight.data.simulation.Checkpoint
import com.example.smarttrafficlight.data.simulation.CheckpointTracker
import com.example.smarttrafficlight.data.simulation.IDEAL_CHECKPOINT_SECONDS
import com.example.smarttrafficlight.data.simulation.VirtualGpsSimulator
import com.example.smarttrafficlight.data.simulation.VirtualGpsState
import com.example.smarttrafficlight.data.simulation.approachDirectionLabel
import com.example.smarttrafficlight.feature.setup.PatientType
import com.example.smarttrafficlight.feature.setup.SimulationSetup
import com.example.smarttrafficlight.ui.design.AppColors
import com.example.smarttrafficlight.ui.design.ChipTone
import com.example.smarttrafficlight.ui.design.DesignCard
import com.example.smarttrafficlight.ui.design.InfoRow
import com.example.smarttrafficlight.ui.design.PrimaryPillButton
import com.example.smarttrafficlight.ui.design.SecondaryPillButton
import com.example.smarttrafficlight.ui.design.StatusChip
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val ID_LOCALE: Locale = Locale.forLanguageTag("id-ID")

private const val TICK_MILLIS = 100L
private const val FIREBASE_TIMEOUT_MILLIS = 10_000L
private const val RETRY_INTERVAL_MILLIS = 3_000L

private enum class FinishAction { SUMMARY, CANCEL }

private enum class SendStatus { SENDING, SENT, FAILED }

private data class CheckpointRow(
    val checkpoint: Checkpoint,
    val status: SendStatus
)

/** Jam simulasi: memisahkan waktu BERGERAK dan waktu MENUNGGU (monotonic). */
private class SimClock {
    var lastRealtime: Long = 0L
    var movingMs: Long = 0L
    var waitingMs: Long = 0L
    var isWaiting: Boolean = false

    fun advance(now: Long, maxMovingMs: Long) {
        val dt = (now - lastRealtime).coerceAtLeast(0L)
        lastRealtime = now
        if (isWaiting) {
            waitingMs += dt
        } else {
            movingMs = (movingMs + dt).coerceAtMost(maxMovingMs)
        }
    }
}

/** Penampung non-UI untuk callback/penutupan sesi. */
private class SessionHolder {
    var sessionOpen: Boolean = false
    var lastState: VirtualGpsState? = null
    var positionInFlight: Boolean = false
    val clock = SimClock()
}

// =====================================================
// AMBULANCE SIMULATION SCREEN
// =====================================================
@Composable
fun AmbulanceSimulationScreen(
    config: TrafficMapConfig,
    setup: SimulationSetup,
    account: AmbulanceAccount,
    onBack: () -> Unit,
    summaryContext: SimulationSummaryData? = null,
    onSimulationFinished: (SimulationSummaryData) -> Unit = {}
) {
    val repository = remember { AmbulanceSimulationRepository() }
    val scope = rememberCoroutineScope()
    val holder = remember { SessionHolder() }

    val trafficLightConfig = config.trafficLights[setup.trafficLight]
    val directionLabel = approachDirectionLabel(trafficLightConfig?.approach)

    val identity = remember(account, trafficLightConfig) {
        SessionIdentity(
            account = account,
            approachDirection = directionLabel,
            controllerGroup = trafficLightConfig?.group ?: ""
        )
    }

    // Kecepatan tetap 40 km/jam: durasi ditentukan oleh jarak, bukan input.
    val simulatorResult = remember(config, setup.trafficLight, setup.initialDistance) {
        runCatching {
            VirtualGpsSimulator.forTrafficLight(
                config = config,
                trafficLightId = setup.trafficLight,
                initialDistanceMeters = setup.initialDistance.toDouble()
            )
        }
    }
    val simulator = simulatorResult.getOrNull()

    val tracker = remember(simulator) {
        simulator?.let { CheckpointTracker(it.initialDistanceMeters) }
    }

    val intervalMillis = (setup.markerIntervalSeconds * 1000)
        .toLong().coerceAtLeast(TICK_MILLIS)

    // ---------------- STATE ----------------
    var isRunning by remember(simulator) { mutableStateOf(false) }
    var isStarting by remember(simulator) { mutableStateOf(false) }
    var isFinishing by remember(simulator) { mutableStateOf(false) }
    var hasStarted by remember(simulator) { mutableStateOf(false) }
    var isWaiting by remember(simulator) { mutableStateOf(false) }
    var gpsState by remember(simulator) {
        mutableStateOf(simulator?.positionAt(0L))
    }
    var syncMessage by remember(simulator) {
        mutableStateOf("Belum ada sesi yang dikirim.")
    }
    var syncOk by remember(simulator) { mutableStateOf<Boolean?>(null) }
    var pendingFinalState by remember(simulator) {
        mutableStateOf<VirtualGpsState?>(null)
    }
    var pendingFinishAction by remember(simulator) {
        mutableStateOf<FinishAction?>(null)
    }
    var showReplaceDialog by remember(simulator) { mutableStateOf(false) }
    var showCancelDialog by remember(simulator) { mutableStateOf(false) }
    val checkpointRows = remember(simulator) { mutableStateListOf<CheckpointRow>() }

    // ---------------- CHECKPOINT ----------------
    fun sendCheckpoint(row: CheckpointRow) {
        val index = row.checkpoint.index - 1
        repository.writeCheckpoint(
            checkpoint = row.checkpoint,
            identity = identity,
            patientType = setup.patientType.firebaseValue
        ) { success, _ ->
            if (index in checkpointRows.indices) {
                checkpointRows[index] = checkpointRows[index].copy(
                    status = if (success) SendStatus.SENT else SendStatus.FAILED
                )
            }
        }
    }

    fun emitCheckpoints(list: List<Checkpoint>) {
        list.forEach { cp ->
            val row = CheckpointRow(cp, SendStatus.SENDING)
            checkpointRows.add(row)
            sendCheckpoint(row)
        }
    }

    fun retryFailedCheckpoints() {
        checkpointRows.indices.forEach { i ->
            val row = checkpointRows[i]
            if (row.status == SendStatus.FAILED) {
                val sending = row.copy(status = SendStatus.SENDING)
                checkpointRows[i] = sending
                sendCheckpoint(sending)
            }
        }
    }

    // ---------------- RINGKASAN ----------------
    fun createSummary(finalState: VirtualGpsState): SimulationSummaryData {
        val base = summaryContext ?: SimulationSummaryData(
            trafficLight = setup.trafficLight,
            trafficGroup = setup.trafficGroup,
            initialSignal = "—",
            sourceLabel = "Tidak dilakukan",
            vehicleCount = null,
            densityLabel = null,
            initialDistanceMeters = setup.initialDistance,
            targetDurationSeconds = setup.durationSeconds,
            actualDurationSeconds = 0.0
        )
        return base.copy(
            actualDurationSeconds = finalState.elapsedSeconds,
            completedAtMillis = System.currentTimeMillis(),
            ambulanceName = account.ambulanceName,
            patientType = setup.patientType.label,
            approachDirection = directionLabel,
            waitingSeconds = finalState.waitingSeconds,
            checkpointCount = checkpointRows.size
        )
    }

    // ---------------- SIMPAN STATUS AKHIR ----------------
    suspend fun persistPendingFinish() {
        val finalState = pendingFinalState ?: return
        val action = pendingFinishAction ?: return
        if (isFinishing) return
        isFinishing = true
        try {
            awaitFinishSession(repository, finalState)
            holder.sessionOpen = false
            pendingFinalState = null
            pendingFinishAction = null
            syncOk = true
            syncMessage = when (action) {
                FinishAction.SUMMARY -> "Sesi selesai. Posisi akhir berhasil disimpan."
                FinishAction.CANCEL -> "Simulasi berhasil dibatalkan."
            }
            when (action) {
                FinishAction.SUMMARY -> onSimulationFinished(createSummary(finalState))
                FinishAction.CANCEL -> onBack()
            }
        } catch (error: Exception) {
            syncOk = false
            syncMessage = "Gagal menyimpan status akhir: " +
                    (error.localizedMessage ?: "Kesalahan Firebase") +
                    ". Data tetap aman; coba simpan lagi."
        } finally {
            isFinishing = false
        }
    }

    fun requestFinish(finalState: VirtualGpsState, action: FinishAction) {
        if (isFinishing || pendingFinalState != null) return
        pendingFinalState = finalState
        pendingFinishAction = action
        isRunning = false
        scope.launch { persistPendingFinish() }
    }

    // ---------------- LANGKAH WAKTU ----------------
    fun step(): VirtualGpsState? {
        val sim = simulator ?: return null
        val tr = tracker ?: return null
        holder.clock.advance(SystemClock.elapsedRealtime(), sim.arrivalMovingMillis)
        val state = sim.positionAt(
            movingMillis = holder.clock.movingMs,
            waitingMillis = holder.clock.waitingMs,
            isWaiting = holder.clock.isWaiting
        )
        gpsState = state
        holder.lastState = state
        emitCheckpoints(tr.advance(state.movingSeconds, state.waitingSeconds))
        return state
    }

    fun pushPosition(state: VirtualGpsState) {
        if (holder.positionInFlight) return
        holder.positionInFlight = true
        repository.updatePosition(state, setup.trafficLight, identity) { success, error ->
            holder.positionInFlight = false
            syncOk = success
            syncMessage = if (success) {
                "Terhubung: posisi berhasil diperbarui ke Firebase."
            } else {
                "Gagal mengirim posisi: ${error ?: "Kesalahan Firebase"}"
            }
        }
    }

    // ---------------- LOOP SIMULASI ----------------
    LaunchedEffect(isRunning, simulator) {
        if (!isRunning || simulator == null) return@LaunchedEffect

        holder.clock.lastRealtime = SystemClock.elapsedRealtime()
        var lastPush = SystemClock.elapsedRealtime()
        var lastRetry = lastPush

        while (true) {
            delay(TICK_MILLIS)
            val state = step() ?: break

            if (state.status == "ARRIVED") {
                syncMessage = "Ambulans tiba. Menyimpan posisi akhir..."
                requestFinish(state, FinishAction.SUMMARY)
                break
            }

            val now = SystemClock.elapsedRealtime()
            if (now - lastPush >= intervalMillis) {
                lastPush = now
                pushPosition(state)
            }
            if (now - lastRetry >= RETRY_INTERVAL_MILLIS) {
                lastRetry = now
                retryFailedCheckpoints()
            }
        }
    }

    // Sesi tidak boleh tetap "aktif" bila layar ditutup di tengah jalan.
    DisposableEffect(simulator) {
        onDispose {
            val last = holder.lastState
            if (holder.sessionOpen && last != null) {
                holder.sessionOpen = false
                repository.finishSession(last.copy(status = "CANCELLED")) { _, _ -> }
            }
        }
    }

    // ---------------- AKSI ----------------
    fun beginSession() {
        val sim = simulator ?: return
        scope.launch {
            isStarting = true
            syncOk = null
            syncMessage = "Menyimpan sesi awal ke Firebase..."
            try {
                val initial = sim.positionAt(0L)
                awaitStartSession(
                    repository, setup, identity, sim.idealDurationSeconds, initial
                )
                holder.clock.apply {
                    movingMs = 0L; waitingMs = 0L; isWaiting = false
                    lastRealtime = SystemClock.elapsedRealtime()
                }
                holder.sessionOpen = true
                holder.lastState = initial
                gpsState = initial
                hasStarted = true
                syncOk = true
                syncMessage = "Terhubung: sesi awal berhasil disimpan."
                isRunning = true
            } catch (error: Exception) {
                syncOk = false
                syncMessage = "Gagal memulai simulasi: " +
                        (error.localizedMessage ?: "Kesalahan Firebase")
            } finally {
                isStarting = false
            }
        }
    }

    fun startSimulation() {
        if (simulator == null || isStarting || isRunning ||
            isFinishing || pendingFinalState != null
        ) return
        isStarting = true
        syncMessage = "Memeriksa sesi sebelumnya..."
        repository.readSessionStatus { status, error ->
            isStarting = false
            when {
                error != null -> {
                    syncOk = false
                    syncMessage = "Tidak dapat memeriksa sesi sebelumnya: $error"
                }
                status == "running" -> showReplaceDialog = true
                else -> beginSession()
            }
        }
    }

    fun toggleWaiting() {
        if (!isRunning || isFinishing) return
        // Catat waktu sampai detik ini SEBELUM berpindah mode.
        step()
        holder.clock.isWaiting = !holder.clock.isWaiting
        isWaiting = holder.clock.isWaiting
        val sim = simulator ?: return
        val state = sim.positionAt(
            holder.clock.movingMs, holder.clock.waitingMs, holder.clock.isWaiting
        )
        gpsState = state
        holder.lastState = state
        pushPosition(state)
    }

    fun finishSimulationManually() {
        if (simulator == null || !isRunning || isFinishing) return
        val state = step() ?: return
        val finalState = if (state.status == "ARRIVED") state
        else state.copy(status = "FINISHED", speedMetersPerSecond = 0.0)
        gpsState = finalState
        requestFinish(finalState, FinishAction.SUMMARY)
    }

    fun cancelSimulation() {
        if (simulator == null || !isRunning || isFinishing) return
        val state = step() ?: return
        val cancelled = state.copy(status = "CANCELLED", speedMetersPerSecond = 0.0)
        gpsState = cancelled
        requestFinish(cancelled, FinishAction.CANCEL)
    }

    BackHandler(enabled = isRunning || isStarting || isFinishing) {
        if (isRunning) showCancelDialog = true
    }

    // =====================================================
    // DIALOG
    // =====================================================
    if (showReplaceDialog) {
        AlertDialog(
            onDismissRequest = { showReplaceDialog = false },
            title = { Text("Ganti sesi aktif?") },
            text = {
                Text(
                    "Akun ini masih memiliki sesi berstatus berjalan. " +
                            "Memulai sesi baru akan menggantikannya dan menghapus " +
                            "checkpoint sesi lama."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showReplaceDialog = false
                    beginSession()
                }) { Text("Ganti sesi", color = AppColors.RedDark) }
            },
            dismissButton = {
                TextButton(onClick = { showReplaceDialog = false }) { Text("Batal") }
            }
        )
    }

    if (showCancelDialog) {
        AlertDialog(
            onDismissRequest = { showCancelDialog = false },
            title = { Text("Batalkan simulasi?") },
            text = { Text("Simulasi yang sedang berjalan akan ditutup dengan status dibatalkan.") },
            confirmButton = {
                TextButton(onClick = {
                    showCancelDialog = false
                    cancelSimulation()
                }) { Text("Batalkan", color = AppColors.RedDark) }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }) { Text("Lanjutkan") }
            }
        )
    }

    // =====================================================
    // TAMPILAN
    // =====================================================
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.Background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // HEADER
            val canGoBack = !isRunning && !isStarting && !isFinishing &&
                    pendingFinalState == null
            Row(
                modifier = Modifier.fillMaxWidth().height(56.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                        .border(1.dp, AppColors.Border, CircleShape)
                        .clickable(enabled = canGoBack, onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Kembali",
                        tint = if (canGoBack) AppColors.TextPrimary else AppColors.Border
                    )
                }
                Column {
                    Text(
                        "Simulasi Ambulans",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = AppColors.TextPrimary
                    )
                    Text(
                        account.ambulanceName,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = AppColors.TextSecondary
                    )
                }
            }

            if (simulator == null) {
                DesignCard {
                    Text(
                        "Simulasi tidak dapat dibuat",
                        fontWeight = FontWeight.Bold,
                        color = AppColors.RedFg
                    )
                    Text(
                        simulatorResult.exceptionOrNull()?.localizedMessage
                            ?: "Periksa konfigurasi Firebase.",
                        color = AppColors.TextPrimary
                    )
                }
            } else {
                val current = gpsState ?: simulator.positionAt(0L)

                // HERO: TUJUAN + IDENTITAS SESI
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(AppColors.Red)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Tujuan ambulans", color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
                    Text(
                        setup.trafficLight,
                        color = Color.White,
                        fontSize = 38.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        "Kelompok ${setup.trafficGroup} · datang dari $directionLabel",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 6.dp)
                    ) {
                        StatusChip(
                            setup.patientType.label,
                            if (setup.patientType == PatientType.EMERGENCY)
                                ChipTone.NEUTRAL else ChipTone.BLUE
                        )
                        StatusChip(account.ambulanceName, ChipTone.NEUTRAL)
                    }
                }

                // STATUS
                val (statusText, statusTone) = when {
                    current.status == "ARRIVED" -> "TIBA DI TUJUAN" to ChipTone.GREEN
                    current.status == "CANCELLED" -> "DIBATALKAN" to ChipTone.RED
                    current.status == "FINISHED" -> "SELESAI MANUAL" to ChipTone.NEUTRAL
                    isRunning && isWaiting -> "MENUNGGU / BERHENTI" to ChipTone.AMBER
                    isRunning -> "AMBULANS BERGERAK" to ChipTone.GREEN
                    hasStarted -> "SIMULASI DIHENTIKAN" to ChipTone.NEUTRAL
                    else -> "SIAP DIMULAI" to ChipTone.BLUE
                }
                DesignCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Status", color = AppColors.TextSecondary, fontSize = 13.sp)
                        StatusChip(statusText, statusTone)
                    }
                    ProgressBar(current.progress.toFloat())
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "${(current.progress * 100).toInt()}%",
                            fontWeight = FontWeight.Bold,
                            color = AppColors.TextPrimary
                        )
                        Text(
                            "${fmt(current.elapsedSeconds, 1)} dtk berjalan",
                            color = AppColors.TextSecondary,
                            fontSize = 13.sp
                        )
                    }
                }

                // KECEPATAN DAN WAKTU
                DesignCard {
                    Text("Kecepatan & waktu", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    InfoRow(
                        "Kecepatan target",
                        "${fmt(AMBULANCE_TARGET_SPEED_KMH, 0)} km/jam",
                        emphasize = true
                    )
                    InfoRow("Kecepatan aktual", "${fmt(current.speedKmh, 1)} km/jam")
                    InfoRow("Jarak ditempuh", "${fmt(current.distanceTravelledMeters, 1)} m")
                    InfoRow("Jarak tersisa", "${fmt(current.distanceRemainingMeters, 1)} m")
                    InfoRow("Waktu berjalan", "${fmt(current.elapsedSeconds, 2)} dtk")
                    InfoRow("Waktu bergerak", "${fmt(current.movingSeconds, 2)} dtk")
                    InfoRow("Waktu menunggu", "${fmt(current.waitingSeconds, 2)} dtk")
                    InfoRow(
                        "Waktu ideal total",
                        "${fmt(simulator.idealDurationSeconds, 2)} dtk"
                    )
                }

                // KOORDINAT
                DesignCard {
                    Text("Koordinat GPS virtual", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    InfoRow("Latitude", fmt(current.latitude, 6))
                    InfoRow("Longitude", fmt(current.longitude, 6))
                }

                // CHECKPOINT 5 M
                val sent = checkpointRows.count { it.status == SendStatus.SENT }
                val failed = checkpointRows.count { it.status == SendStatus.FAILED }
                val sending = checkpointRows.count { it.status == SendStatus.SENDING }
                DesignCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Checkpoint 5 m", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        StatusChip(
                            "${checkpointRows.size} / ${tracker?.totalCheckpoints ?: 0}",
                            ChipTone.NEUTRAL
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusChip("Terkirim $sent", ChipTone.GREEN)
                        if (sending > 0) StatusChip("Mengirim $sending", ChipTone.AMBER)
                        if (failed > 0) StatusChip("Gagal $failed", ChipTone.RED)
                    }
                    Text(
                        "Ideal ${fmt(IDEAL_CHECKPOINT_SECONDS, 2)} dtk per 5 m pada " +
                                "${fmt(AMBULANCE_TARGET_SPEED_KMH, 0)} km/jam. " +
                                "Baris bertanda * melewati periode menunggu.",
                        color = AppColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    CheckpointTable(checkpointRows.takeLast(8).reversed())
                    if (failed > 0) {
                        SecondaryPillButton(
                            text = "Kirim ulang $failed checkpoint gagal",
                            onClick = { retryFailedCheckpoints() }
                        )
                    }
                }

                // SINKRONISASI FIREBASE
                DesignCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Sinkronisasi Firebase", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        when (syncOk) {
                            true -> StatusChip("Tersambung", ChipTone.GREEN)
                            false -> StatusChip("Bermasalah", ChipTone.RED)
                            null -> StatusChip("Menunggu", ChipTone.NEUTRAL)
                        }
                    }
                    Text(
                        syncMessage,
                        color = if (syncOk == false) AppColors.RedFg else AppColors.TextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }

                // TOMBOL
                if (isRunning) {
                    SecondaryPillButton(
                        text = if (isWaiting) "Lanjut bergerak" else "Berhenti sementara (menunggu)",
                        onClick = { toggleWaiting() },
                        enabled = !isFinishing
                    )
                    PrimaryPillButton(
                        text = if (isFinishing) "Menyelesaikan..." else "Selesaikan Simulasi",
                        onClick = { finishSimulationManually() },
                        enabled = !isFinishing
                    )
                    SecondaryPillButton(
                        text = "Batalkan",
                        onClick = { showCancelDialog = true },
                        enabled = !isFinishing
                    )
                } else if (pendingFinalState != null) {
                    PrimaryPillButton(
                        text = if (isFinishing) "Menyimpan..." else "Coba Simpan Lagi",
                        onClick = { scope.launch { persistPendingFinish() } },
                        enabled = !isFinishing
                    )
                } else if (!hasStarted) {
                    PrimaryPillButton(
                        text = if (isStarting) "Menghubungkan Firebase..." else "Mulai Simulasi",
                        onClick = { startSimulation() },
                        enabled = !isStarting && !isFinishing
                    )
                }

                Text(
                    "GPS ini koordinat virtual. Posisi simulasi dikirim ke Firebase, " +
                            "bukan GPS fisik HP. Kecepatan target tetap 40 km/jam.",
                    color = AppColors.TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }
        }
    }
}

// =====================================================
// KOMPONEN
// =====================================================
@Composable
private fun CheckpointTable(rows: List<CheckpointRow>) {
    if (rows.isEmpty()) {
        Text(
            "Belum ada checkpoint tercatat.",
            color = AppColors.TextSecondary,
            fontSize = 13.sp
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            HeaderCell("Jarak", 1.1f)
            HeaderCell("Gerak (dtk)", 1.2f)
            HeaderCell("Selisih", 1f)
            HeaderCell("Kumulatif", 1.2f)
            HeaderCell("Kirim", 0.8f)
        }
        rows.forEach { row ->
            val cp = row.checkpoint
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (cp.includesWait) AppColors.AmberBg else AppColors.Background)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Cell("${fmt(cp.distanceEndMeters, 0)} m${if (cp.includesWait) "*" else ""}", 1.1f)
                Cell(fmt(cp.movingDeltaSeconds, 2), 1.2f)
                Cell(signed(cp.movingDeviationSeconds), 1f)
                Cell(fmt(cp.cumulativeSeconds, 2), 1.2f)
                Cell(
                    when (row.status) {
                        SendStatus.SENT -> "✓"
                        SendStatus.SENDING -> "…"
                        SendStatus.FAILED -> "!"
                    },
                    0.8f,
                    color = when (row.status) {
                        SendStatus.SENT -> AppColors.GreenFg
                        SendStatus.SENDING -> AppColors.AmberFg
                        SendStatus.FAILED -> AppColors.RedFg
                    }
                )
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.HeaderCell(text: String, weight: Float) {
    Text(
        text,
        modifier = Modifier.weight(weight).padding(horizontal = 6.dp),
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = AppColors.TextSecondary
    )
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Cell(
    text: String,
    weight: Float,
    color: Color = AppColors.TextPrimary
) {
    Text(
        text,
        modifier = Modifier.weight(weight),
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = color
    )
}

@Composable
private fun ProgressBar(progress: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(CircleShape)
            .background(AppColors.Track)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(8.dp)
                .clip(CircleShape)
                .background(AppColors.Red)
        )
    }
}

private fun fmt(value: Double, decimals: Int): String =
    String.format(ID_LOCALE, "%.${decimals}f", value)

private fun signed(value: Double): String {
    val text = String.format(ID_LOCALE, "%.2f", Math.abs(value))
    return when {
        value > 0.004 -> "+$text"
        value < -0.004 -> "-$text"
        else -> text
    }
}

// =====================================================
// FIREBASE HELPER (dengan batas waktu agar UI tidak macet saat offline)
// =====================================================
private suspend fun awaitStartSession(
    repository: AmbulanceSimulationRepository,
    setup: SimulationSetup,
    identity: SessionIdentity,
    idealDurationSeconds: Double,
    initialState: VirtualGpsState
) {
    val result = withTimeoutOrNull(FIREBASE_TIMEOUT_MILLIS) {
        suspendCancellableCoroutine<Unit> { continuation ->
            repository.startSession(
                setup, identity, idealDurationSeconds, initialState
            ) { success, error ->
                if (continuation.isActive) {
                    if (success) continuation.resume(Unit)
                    else continuation.resumeWithException(
                        IllegalStateException(error ?: "Gagal menyimpan sesi awal.")
                    )
                }
            }
        }
    }
    if (result == null) {
        throw IllegalStateException("Koneksi Firebase lambat atau terputus. Coba lagi.")
    }
}

private suspend fun awaitFinishSession(
    repository: AmbulanceSimulationRepository,
    finalState: VirtualGpsState
) {
    val result = withTimeoutOrNull(FIREBASE_TIMEOUT_MILLIS) {
        suspendCancellableCoroutine<Unit> { continuation ->
            repository.finishSession(finalState) { success, error ->
                if (continuation.isActive) {
                    if (success) continuation.resume(Unit)
                    else continuation.resumeWithException(
                        IllegalStateException(error ?: "Gagal menyelesaikan sesi.")
                    )
                }
            }
        }
    }
    if (result == null) {
        throw IllegalStateException("Koneksi Firebase lambat atau terputus.")
    }
}