package de.archivegate.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WgConfigTextTest {

    // Beispielwerte, keine echten Schlüssel.
    private val proton = """
        [Interface]
        # Key for test
        PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
        Address = 10.2.0.2/32
        DNS = 10.2.0.1
        ExcludedApplications = com.example.bank

        [Peer]
        PublicKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = 198.51.100.7:51820
    """.trimIndent()

    @Test
    fun `nur ArchiveGate wird getunnelt, fremde Filter fliegen raus`() {
        val out = WgConfigText.restrictToApp(proton, "de.archivegate")
        assertTrue(out.contains("IncludedApplications = de.archivegate"))
        assertFalse(out.contains("ExcludedApplications"))
        // Filter steht im Interface-Abschnitt, nicht beim Peer
        assertTrue(out.indexOf("IncludedApplications") < out.indexOf("[Peer]"))
        assertTrue(out.contains("Endpoint = 198.51.100.7:51820"))
    }

    @Test
    fun `vorhandene IncludedApplications werden ersetzt`() {
        val cfg = proton.replace("ExcludedApplications = com.example.bank", "IncludedApplications = com.other.app")
        val out = WgConfigText.restrictToApp(cfg, "de.archivegate")
        assertFalse(out.contains("com.other.app"))
        assertEquals(1, Regex("IncludedApplications").findAll(out).count())
    }

    @Test
    fun `Windows-Zeilenenden und Interface am Ende`() {
        val cfg = "[Peer]\r\nPublicKey = X\r\n[Interface]\r\nPrivateKey = Y\r\nAddress = 10.0.0.2/32\r\n"
        val out = WgConfigText.restrictToApp(cfg, "de.archivegate")
        assertFalse(out.contains("\r"))
        assertTrue(out.trimEnd().endsWith("IncludedApplications = de.archivegate"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `ohne Interface-Abschnitt wird abgelehnt`() {
        WgConfigText.restrictToApp("[Peer]\nPublicKey = X\n", "de.archivegate")
    }

    @Test
    fun `Profilname wird bereinigt und gekuerzt`() {
        assertEquals("proton-DE-free_", WgConfigText.profileName("/x/y/proton-DE-free 12.conf"))
        assertEquals("profil", WgConfigText.profileName(".conf"))
    }

    @Test
    fun `Vorpruefung erkennt WireGuard-Text`() {
        assertTrue(WgConfigText.looksLikeWireGuard(proton))
        assertFalse(WgConfigText.looksLikeWireGuard("hallo welt"))
    }
}
