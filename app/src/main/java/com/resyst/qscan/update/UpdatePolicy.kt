package com.resyst.qscan.update

/** Pure decisions of the updater, kept free of Android types so they are unit-testable. */
internal object UpdatePolicy {

    fun isNewer(installedCode: Int, candidateCode: Int): Boolean = candidateCode > installedCode

    /**
     * Whether a version check should hit the network now.
     * A forced check always runs; otherwise it needs auto-check on and [intervalMs] since the last one
     * (a clock that moved backwards counts as due).
     */
    fun shouldCheck(
        nowMs: Long,
        lastCheckMs: Long,
        intervalMs: Long,
        force: Boolean,
        autoEnabled: Boolean
    ): Boolean = when {
        force -> true
        !autoEnabled -> false
        lastCheckMs <= 0L || nowMs < lastCheckMs -> true
        else -> nowMs - lastCheckMs >= intervalMs
    }

    /** One notification per release: only when newer than installed and not yet announced. */
    fun shouldNotify(installedCode: Int, candidateCode: Int, lastNotifiedCode: Int): Boolean =
        isNewer(installedCode, candidateCode) && candidateCode != lastNotifiedCode
}
