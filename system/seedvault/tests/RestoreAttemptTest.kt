// SPDX-License-Identifier: Apache-2.0
package com.stevesoltys.seedvault.restore

import com.stevesoltys.seedvault.restore.RestoreAttempt.Start
import com.stevesoltys.seedvault.restore.RestoreAttempt.State

fun testRestoreAttempt() {
    // Nothing selected completes without a session and is not retried as a failure.
    RestoreAttempt().apply {
        check(start(0) == Start.NOTHING_SELECTED && state == State.FINISHED)
        check(start(3) == Start.IGNORE)
        check(!finish() && !cancel())
    }
    // Every app deselected: AppSelectionManager still keeps @pm@ (and drops @end@). Filtered for
    // the provider and sorted as AppDataRestoreManager passes it, that is no app to restore.
    val allDeselected = listOf("@pm@")
    check(restorableCount(allDeselected) == 0 && restorableCount(listOf("@pm@", "@end@")) == 0)
    RestoreAttempt().apply {
        check(start(restorableCount(allDeselected)) == Start.NOTHING_SELECTED && state == State.FINISHED)
    }
    // One app (or a system data package) still selected beside @pm@ starts a real session.
    check(restorableCount(listOf("org.example.notes", "@pm@")) == 1)
    check(restorableCount(listOf("com.android.providers.settings", "@pm@")) == 1)
    RestoreAttempt().apply {
        check(start(restorableCount(listOf("org.example.notes", "@pm@"))) == Start.RESTORE && running)
    }
    // A normal attempt publishes exactly one result. Cancel after a result changes nothing.
    RestoreAttempt().apply {
        check(start(2) == Start.RESTORE && running)
        check(finish() && state == State.FINISHED && !running)
        check(!finish() && !cancel() && state == State.FINISHED)
        check(start(2) == Start.IGNORE)
    }
    // Cancel while running: late callbacks and errors cannot publish a result.
    RestoreAttempt().apply {
        check(start(5) == Start.RESTORE)
        check(cancel() && state == State.CANCELLED && !running)
        check(!finish() && !cancel() && state == State.CANCELLED)
    }
    // Cancel before the worker started: the queued start never opens a session.
    RestoreAttempt().apply {
        check(cancel() && start(5) == Start.IGNORE && state == State.CANCELLED)
    }
    // A startup error before the session publishes its failure once.
    RestoreAttempt().apply {
        check(finish() && start(1) == Start.IGNORE)
    }
    // Missing restore sets: ask Android once more, then let restorePackages() decide.
    RestoreAttempt().apply {
        check(requestSetsAgain(found = false))
        check(!requestSetsAgain(found = false))
    }
    check(!RestoreAttempt().requestSetsAgain(found = true))
    // Back: running asks to stop; failure leaves for the wizard; success continues.
    check(SetupRestoreBack.of(null) == SetupRestoreBack.ASK_TO_STOP)
    check(SetupRestoreBack.of(true) == SetupRestoreBack.LEAVE)
    check(SetupRestoreBack.of(false) == SetupRestoreBack.CONTINUE)
    println("Restore attempt tests passed")
}
