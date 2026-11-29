package com.example.kegelexercise.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.IBinder
import android.os.PowerManager
import com.example.kegelexercise.TimerPhase
import com.example.kegelexercise.TimerState
import com.example.kegelexercise.data.db.ExerciseRecord
import com.example.kegelexercise.data.repository.ExerciseRepository
import com.example.kegelexercise.util.NotificationHelper
import com.example.kegelexercise.util.VibrationHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import javax.inject.Inject

@AndroidEntryPoint
class TimerService : Service() {

    @Inject lateinit var repository: ExerciseRepository
    @Inject lateinit var vibrationHelper: VibrationHelper
    @Inject lateinit var notificationHelper: NotificationHelper

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    companion object {
        private val _timerState = MutableStateFlow(TimerState())
        val timerState: StateFlow<TimerState> = _timerState.asStateFlow()

        const val ACTION_START = "com.example.kegelexercise.START"
        const val ACTION_STOP = "com.example.kegelexercise.STOP"
        const val EXTRA_DURATION_MIN = "duration_minutes"
        const val EXTRA_TIGHTEN_SEC = "tighten_seconds"
        const val EXTRA_RELAX_SEC = "relax_seconds"
        const val EXTRA_VIBRATION_LEVEL = "vibration_level"

        /**
         * Clears the terminal COMPLETED state once the UI has shown the result screen.
         * The service deliberately leaves COMPLETED in place after it dies so the screen
         * can render the summary; without this the next session would open on a stale
         * COMPLETED state.
         */
        fun acknowledgeCompletion() {
            if (_timerState.value.phase == TimerPhase.COMPLETED) {
                _timerState.value = TimerState()
            }
        }
    }

    private val binder = LocalBinder()

    inner class LocalBinder : Binder() {
        fun getService(): TimerService = this@TimerService
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val durationMin = intent.getIntExtra(EXTRA_DURATION_MIN, 5)
                val tightenSec = intent.getIntExtra(EXTRA_TIGHTEN_SEC, 5)
                val relaxSec = intent.getIntExtra(EXTRA_RELAX_SEC, 5)
                val vibrationLevel = intent.getIntExtra(EXTRA_VIBRATION_LEVEL, 7)
                startForeground(
                    NotificationHelper.NOTIF_TIMER_ID,
                    notificationHelper.buildTimerNotification("運動進行中..."),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
                startTimer(durationMin, tightenSec, relaxSec, vibrationLevel)
            }
            ACTION_STOP -> finishSession(wasCompleted = false)
            else -> {
                // Null or unknown intent (e.g. a system-initiated restart): nothing to run.
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private var timerJob: Job? = null

    /**
     * Keeps the CPU running while the screen is off. A foreground service alone does not
     * prevent the CPU from sleeping, so `delay()` would stall and phase-change vibrations
     * would stop firing until the screen is turned back on.
     */
    private var wakeLock: PowerManager.WakeLock? = null

    private fun acquireWakeLock(timeoutMs: Long) {
        releaseWakeLock()
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KegelExercise:Timer").apply {
            setReferenceCounted(false)
            acquire(timeoutMs)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }
    private var sessionStartTime: LocalDateTime = LocalDateTime.now()
    private var currentVibrationLevel: Int = 7

    /** Guards a second stop, or a stop delivered to a fresh instance, from writing a bogus record. */
    private var sessionActive = false
    private var elapsedSeconds = 0
    private var completedCycles = 0
    private var currentTightenSec = 0
    private var currentRelaxSec = 0

    private fun startTimer(durationMin: Int, tightenSec: Int, relaxSec: Int, vibrationLevel: Int = 7) {
        timerJob?.cancel()
        sessionStartTime = LocalDateTime.now()
        val totalSeconds = durationMin * 60
        currentVibrationLevel = vibrationLevel
        currentTightenSec = tightenSec
        currentRelaxSec = relaxSec
        elapsedSeconds = 0
        completedCycles = 0
        sessionActive = true
        // Session length plus a margin for the final save; the timeout is a safety net in
        // case the release path is never reached.
        acquireWakeLock(totalSeconds * 1000L + 60_000L)

        _timerState.value = TimerState(
            phase = TimerPhase.TIGHTEN,
            phaseRemainingSeconds = tightenSec,
            totalRemainingSeconds = totalSeconds,
            currentCycle = 0,
            totalDurationSeconds = totalSeconds,
            tightenSeconds = tightenSec,
            relaxSeconds = relaxSec
        )
        vibrationHelper.vibratePhaseChange(vibrationLevel)

        timerJob = serviceScope.launch {
            var totalRemaining = totalSeconds
            var phaseRemaining = tightenSec
            var isTighten = true

            while (totalRemaining > 0) {
                delay(1000L)
                totalRemaining--
                phaseRemaining--
                elapsedSeconds = totalSeconds - totalRemaining

                if (phaseRemaining <= 0 && totalRemaining > 0) {
                    isTighten = !isTighten
                    if (isTighten) completedCycles++
                    phaseRemaining = if (isTighten) tightenSec else relaxSec
                    vibrationHelper.vibratePhaseChange(vibrationLevel)
                }

                _timerState.value = TimerState(
                    phase = if (isTighten) TimerPhase.TIGHTEN else TimerPhase.RELAX,
                    phaseRemainingSeconds = phaseRemaining,
                    totalRemainingSeconds = totalRemaining,
                    currentCycle = completedCycles,
                    totalDurationSeconds = totalSeconds,
                    tightenSeconds = tightenSec,
                    relaxSeconds = relaxSec
                )

                if (totalRemaining % 5 == 0) {
                    notificationHelper.updateTimerNotification(formatTime(totalRemaining))
                }
            }

            finishSession(wasCompleted = true)
        }
    }

    /**
     * Ends the session: publishes the terminal COMPLETED state, persists the record, and
     * only then tears the service down. Shutting down first used to cancel [serviceScope]
     * mid-write and lose the record.
     */
    @Synchronized
    private fun finishSession(wasCompleted: Boolean) {
        if (!sessionActive) {
            // Stale stop: the session already ended, possibly on a previous instance of
            // this service. Do not write a second, empty record.
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        sessionActive = false
        timerJob?.cancel()

        val elapsed = elapsedSeconds
        val cycles = completedCycles
        val tightenSec = currentTightenSec
        val relaxSec = currentRelaxSec
        val startedAt = sessionStartTime
        // Round to the nearest minute so a session stopped at 4:50 is not recorded as 4.
        val durationMin = (elapsed + 30) / 60

        _timerState.value = TimerState(
            phase = TimerPhase.COMPLETED,
            phaseRemainingSeconds = 0,
            totalRemainingSeconds = 0,
            currentCycle = cycles,
            totalDurationSeconds = elapsed,
            tightenSeconds = tightenSec,
            relaxSeconds = relaxSec,
            elapsedSeconds = elapsed,
            wasCompleted = wasCompleted
        )

        serviceScope.launch {
            withContext(NonCancellable) {
                repository.saveRecord(
                    ExerciseRecord(
                        date = startedAt.toLocalDate(),
                        startTime = startedAt,
                        durationMinutes = durationMin,
                        tightenSeconds = tightenSec,
                        relaxSeconds = relaxSec,
                        completedCycles = cycles,
                        wasCompleted = wasCompleted
                    )
                )
                if (wasCompleted) {
                    vibrationHelper.vibrateCompletion(currentVibrationLevel)
                    notificationHelper.showCompletionNotification()
                }
            }
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Only reset when the service dies with a session still running (e.g. killed by the
        // system). A normal finish leaves COMPLETED in place for the result screen.
        if (sessionActive) {
            sessionActive = false
            timerJob?.cancel()
            _timerState.value = TimerState()
        }
        releaseWakeLock()
        serviceScope.cancel()
    }

    private fun formatTime(seconds: Int): String =
        "%02d:%02d".format(seconds / 60, seconds % 60)
}
