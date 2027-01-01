package com.iamfaizankhalid.mithaq.core.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppWakeManifestTest {
    @Test
    fun parsesCommaSeparatedPortsWithWhitespaceAndDuplicates() {
        assertEquals(
            setOf(1, 2, 443),
            AppWakeManifest.parsePorts("1, 2,443,1"),
        )
        assertEquals(setOf(65535), AppWakeManifest.parsePorts("65535"))
    }

    @Test
    fun rejectsMissingMalformedOrOutOfRangePorts() {
        assertNull(AppWakeManifest.parsePorts(null))
        assertNull(AppWakeManifest.parsePorts(""))
        assertNull(AppWakeManifest.parsePorts("  "))
        assertNull(AppWakeManifest.parsePorts("0"))
        assertNull(AppWakeManifest.parsePorts("65536"))
        assertNull(AppWakeManifest.parsePorts("-1"))
        assertNull(AppWakeManifest.parsePorts("1,,2"))
        assertNull(AppWakeManifest.parsePorts("1,abc"))
        assertNull(AppWakeManifest.parsePorts("1,"))
    }

    @Test
    fun boundsTheNumberOfDeclaredPorts() {
        val max = (1..AppWakeManifest.MAX_PORTS).joinToString(",")
        assertEquals(AppWakeManifest.MAX_PORTS, AppWakeManifest.parsePorts(max)?.size)
        val tooMany = (1..(AppWakeManifest.MAX_PORTS + 1)).joinToString(",")
        assertNull(AppWakeManifest.parsePorts(tooMany))
    }
}
