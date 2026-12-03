package com.resyst.qscan.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    private val hour = 60L * 60 * 1000
    private val interval = 6 * hour

    @Test fun versionComparison() {
        assertTrue(UpdatePolicy.isNewer(1, 2))
        assertFalse(UpdatePolicy.isNewer(2, 2))
        assertFalse(UpdatePolicy.isNewer(3, 2))
    }

    @Test fun forcedAlwaysChecks() =
        assertTrue(UpdatePolicy.shouldCheck(10, 9, interval, force = true, autoEnabled = false))

    @Test fun disabledAutoNeverChecks() =
        assertFalse(UpdatePolicy.shouldCheck(100 * hour, 0, interval, force = false, autoEnabled = false))

    @Test fun neverCheckedIsDue() =
        assertTrue(UpdatePolicy.shouldCheck(1000, 0, interval, force = false, autoEnabled = true))

    @Test fun throttleWindow() {
        val last = 100 * hour
        assertFalse(UpdatePolicy.shouldCheck(last + 5 * hour, last, interval, false, true))
        assertTrue(UpdatePolicy.shouldCheck(last + 6 * hour, last, interval, false, true))
    }

    @Test fun clockMovedBackwardsIsDue() =
        assertTrue(UpdatePolicy.shouldCheck(5, 100 * hour, interval, false, true))

    @Test fun notifiesOncePerRelease() {
        assertTrue(UpdatePolicy.shouldNotify(1, 2, 0))
        assertFalse(UpdatePolicy.shouldNotify(1, 2, 2))
        assertTrue(UpdatePolicy.shouldNotify(1, 3, 2))
        assertFalse(UpdatePolicy.shouldNotify(2, 2, 0))
    }

    @Test fun signatureMatching() {
        assertTrue(SignatureMatcher.matches(setOf("a"), setOf("a")))
        assertTrue(SignatureMatcher.matches(setOf("a", "b"), setOf("b", "c")))
        assertFalse(SignatureMatcher.matches(setOf("a"), setOf("b")))
        assertFalse(SignatureMatcher.matches(emptySet(), setOf("a")))
        assertFalse(SignatureMatcher.matches(setOf("a"), emptySet()))
    }

    @Test fun sha256Hex() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.hex("abc".toByteArray())
        )
    }
}
