package de.archivegate.core.settings

import de.archivegate.core.settings.SettingsInput.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsInputTest {

    @Test
    fun `DoH-Adresse wird normalisiert`() {
        assertEquals(Result.Ok("https://dns.example.net/dns-query"), SettingsInput.dohUrl(" https://DNS.example.net "))
        assertEquals(Result.Ok("https://dns.example.net/dns-query"), SettingsInput.dohUrl("https://dns.example.net/"))
        assertEquals(Result.Ok("https://dns.example.net:8443/custom?x=1"), SettingsInput.dohUrl("https://dns.example.net:8443/custom?x=1"))
    }

    @Test
    fun `DoH ohne https oder mit Zugangsdaten wird abgelehnt`() {
        assertTrue(SettingsInput.dohUrl("http://dns.example.net/dns-query") is Result.Invalid)
        assertTrue(SettingsInput.dohUrl("dns.example.net") is Result.Invalid)
        assertTrue(SettingsInput.dohUrl("https://user:pw@dns.example.net/") is Result.Invalid)
        assertTrue(SettingsInput.dohUrl("") is Result.Invalid)
    }

    private val onion = "a".repeat(52) + "2345.onion" // 56 Zeichen, Base32-Alphabet

    @Test
    fun `Onion-Adresse auch aus eingefuegter URL`() {
        assertEquals(Result.Ok(onion), SettingsInput.onionAddress(onion))
        assertEquals(Result.Ok(onion), SettingsInput.onionAddress("http://${onion.uppercase()}/search?q=x"))
        assertEquals(Result.Ok(""), SettingsInput.onionAddress("  "))
    }

    @Test
    fun `ungueltige Onion-Adressen`() {
        assertTrue(SettingsInput.onionAddress("abcdefghij234567.onion") is Result.Invalid) // v2
        assertTrue(SettingsInput.onionAddress("a".repeat(55) + ".onion") is Result.Invalid)
        assertTrue(SettingsInput.onionAddress("a".repeat(55) + "1.onion") is Result.Invalid) // 1 nicht Base32
        assertTrue(SettingsInput.onionAddress("annas-archive.gl") is Result.Invalid)
    }
}
