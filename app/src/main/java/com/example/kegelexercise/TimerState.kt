package com.example.kegelexercise

enum class TimerPhase {
    IDLE, TIGHTEN, RELAX, COMPLETED
}

data class TimerState(
    val phase: TimerPhase = TimerPhase.IDLE,
    val phaseRemainingSeconds: Int = 0,
    val totalRemainingSeconds: Int = 0,
    val currentCycle: Int = 0,
    val totalDurationSeconds: Int = 0,
    val tightenSeconds: Int = 0,
    val relaxSeconds: Int = 0,
    /** Seconds actually exercised; meaningful once [phase] is COMPLETED. */
    val elapsedSeconds: Int = 0,
    /** True when the session ran to the end, false when the user stopped it early. */
    val wasCompleted: Boolean = false
)
