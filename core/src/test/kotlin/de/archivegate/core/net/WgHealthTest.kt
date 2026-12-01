package de.archivegate.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WgHealthTest {

    private val t0 = 1_800_000_000_000L

    private fun sample(at: Long, handshake: Long, rx: Long = 0, tx: Long = 0) = WgSample(at, handshake, rx, tx)

    @Test
    fun `erster Handshake nach dem Aufbau zaehlt`() {
        assertTrue(WgHealth.initialHandshakeDone(sample(t0 + 3_000, handshake = t0 + 2_500), upStartedAtMillis = t0))
    }

    @Test
    fun `kein oder alter Handshake zaehlt nicht`() {
        assertFalse(WgHealth.initialHandshakeDone(sample(t0 + 15_000, handshake = 0), upStartedAtMillis = t0))
        // Handshake aus einer früheren Sitzung (vor dem Aufbau) beweist nichts über den jetzigen Server.
        assertFalse(WgHealth.initialHandshakeDone(sample(t0 + 15_000, handshake = t0 - 60_000), upStartedAtMillis = t0))
    }

    @Test
    fun `Senden ohne Handshake seit ueber 195 s - Server weg`() {
        val prev = sample(t0, handshake = t0 - 190_000, tx = 1_000)
        val cur = sample(t0 + 20_000, handshake = t0 - 190_000, tx = 5_000)
        assertTrue(WgHealth.serverLost(prev, cur))
    }

    @Test
    fun `ruhender Tunnel ohne Senden ist nicht tot`() {
        val prev = sample(t0, handshake = t0 - 600_000, tx = 1_000)
        val cur = sample(t0 + 20_000, handshake = t0 - 600_000, tx = 1_000)
        assertFalse(WgHealth.serverLost(prev, cur))
    }

    @Test
    fun `aktiver Tunnel mit frischem Handshake ist gesund`() {
        val prev = sample(t0, handshake = t0 - 100_000, tx = 1_000)
        val cur = sample(t0 + 20_000, handshake = t0 - 100_000, tx = 9_000)
        assertFalse(WgHealth.serverLost(prev, cur))
    }
}
