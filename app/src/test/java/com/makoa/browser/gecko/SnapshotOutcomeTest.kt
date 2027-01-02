package com.makoa.browser.gecko

import com.makoa.browser.scraper.autoDetectFailureMessage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.1: snapshot errors must propagate to the dialog instead
 * of being discarded (the v1.0.0 behavior that hid the proven
 * no-active-tab failure on device).
 */
class SnapshotOutcomeTest {

    @Test
    fun retryableErrorsAreReloadFixable() {
        assertTrue(isRetryableSnapshotError("no-active-tab"))
        assertTrue(
            isRetryableSnapshotError(
                "Could not establish connection. " +
                    "Receiving end does not exist.",
            ),
        )
        assertTrue(isRetryableSnapshotError("timeout"))
        assertTrue(
            isRetryableSnapshotError("native-port-not-connected"),
        )
    }

    @Test
    fun nonRetryableErrorsAreNotReloaded() {
        assertFalse(isRetryableSnapshotError("no-links"))
        assertFalse(
            isRetryableSnapshotError("Invalid selector: ["),
        )
    }

    @Test
    fun dialogStatesActualFailure() {
        val noActiveTab = autoDetectFailureMessage(
            SnapshotOutcome.Failure("no-active-tab"),
        )
        assertTrue(noActiveTab.contains("no-active-tab"))
        assertFalse(noActiveTab.contains("Load a listing page first"))

        val noLinks = autoDetectFailureMessage(
            SnapshotOutcome.Failure("no-links"),
        )
        assertTrue(noLinks.contains("no links"))

        val port = autoDetectFailureMessage(
            SnapshotOutcome.Failure("native-port-not-connected"),
        )
        assertTrue(port.contains("not connected"))

        val timeout = autoDetectFailureMessage(
            SnapshotOutcome.Failure("timeout"),
        )
        assertTrue(timeout.contains("timeout"))
    }
}
