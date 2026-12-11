package com.runpro.core.recording

/**
 * A rough time left for [JournalRecovery.restore] (#250), shown while a run is restored.
 *
 * Before the restore has measured itself the estimate comes from the journal size at [BYTES_PER_SECOND], a
 * conservative Galaxy Watch 5 Pro rate (a 1 h 40 min run, 2.6 MB of journal, took about two minutes: #202,
 * #250). Once [MEASURED_FRACTION] of the work is done for at least [MEASURED_MILLIS], the elapsed time is
 * extrapolated instead, so a slower or faster watch corrects the first guess.
 */
object RecoveryEstimate {
    /** Journal bytes restored per second (both reads and the replay) before a measurement exists. */
    const val BYTES_PER_SECOND = 20_000L

    const val MEASURED_FRACTION = 0.05f
    const val MEASURED_MILLIS = 2_000L

    private const val MILLIS_PER_SECOND = 1_000L

    /** Seconds a restore of a [journalBytes] journal should take, rounded up. */
    fun totalSeconds(journalBytes: Long): Long =
        (journalBytes.coerceAtLeast(0) + BYTES_PER_SECOND - 1) / BYTES_PER_SECOND

    /** Seconds left, rounded up, after [fraction] of the restore took [elapsedMillis]. */
    fun remainingSeconds(journalBytes: Long, fraction: Float, elapsedMillis: Long): Long {
        val done = fraction.coerceIn(0f, 1f)
        val remainingMillis = if (done >= MEASURED_FRACTION && elapsedMillis >= MEASURED_MILLIS) {
            elapsedMillis * (1 - done) / done
        } else {
            totalSeconds(journalBytes) * MILLIS_PER_SECOND * (1 - done)
        }
        return (remainingMillis.toLong() + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND
    }
}
