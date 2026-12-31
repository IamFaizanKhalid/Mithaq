package com.iamfaizankhalid.mithaq

import com.iamfaizankhalid.mithaq.core.DiagCheck
import com.iamfaizankhalid.mithaq.core.DiagStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsSummaryTest {
    private fun check(status: Int, group: String = "Network") =
        DiagCheck(group, "Check", status, "")

    @Test
    fun overallReflectsWorstFinishedStatus() {
        assertEquals(
            DiagStatus.PASS,
            diagnosticOverallStatus(
                listOf(check(DiagStatus.PASS), check(DiagStatus.SKIP)),
                running = false,
            ),
        )
        assertEquals(
            DiagStatus.WARN,
            diagnosticOverallStatus(
                listOf(check(DiagStatus.PASS), check(DiagStatus.WARN)),
                running = false,
            ),
        )
        assertEquals(
            DiagStatus.FAIL,
            diagnosticOverallStatus(
                listOf(check(DiagStatus.WARN), check(DiagStatus.FAIL)),
                running = false,
            ),
        )
    }

    @Test
    fun overallStaysRunningUntilEveryCheckFinishes() {
        assertEquals(
            DiagStatus.RUNNING,
            diagnosticOverallStatus(
                listOf(check(DiagStatus.PASS), check(DiagStatus.RUNNING)),
                running = false,
            ),
        )
        assertEquals(
            DiagStatus.RUNNING,
            diagnosticOverallStatus(
                listOf(check(DiagStatus.PASS), check(DiagStatus.PASS)),
                running = true,
            ),
        )
        assertEquals(DiagStatus.RUNNING, diagnosticOverallStatus(emptyList(), running = false))
    }

    @Test
    fun allSkippedIsNotReportedAsPass() {
        assertEquals(
            DiagStatus.SKIP,
            diagnosticOverallStatus(
                listOf(check(DiagStatus.SKIP), check(DiagStatus.SKIP)),
                running = false,
            ),
        )
    }

    @Test
    fun groupStatusHandlesMixedAndSkippedRows() {
        assertEquals(
            DiagStatus.RUNNING,
            diagnosticGroupStatus(listOf(check(DiagStatus.PASS), check(DiagStatus.RUNNING))),
        )
        assertEquals(
            DiagStatus.SKIP,
            diagnosticGroupStatus(listOf(check(DiagStatus.SKIP), check(DiagStatus.SKIP))),
        )
        assertEquals(DiagStatus.RUNNING, diagnosticGroupStatus(emptyList()))
    }
}
