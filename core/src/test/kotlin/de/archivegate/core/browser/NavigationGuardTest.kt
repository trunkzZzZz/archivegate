package de.archivegate.core.browser

import de.archivegate.core.browser.NavigationGuard.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationGuardTest {

    private fun decide(
        from: String?,
        to: String,
        gesture: Boolean = false,
        redirect: Boolean = false,
        direct: Boolean = false,
    ) = NavigationGuard.decide(from, to, gesture, redirect, direct)

    @Test
    fun `Skript-Umleitung auf fremde Website wird blockiert`() {
        assertEquals(
            Decision.Block("ads.example.net"),
            decide("https://mirror.example.org/file/123", "https://ads.example.net/landing"),
        )
    }

    @Test
    fun `Klick des Nutzers auf fremden Link ist erlaubt`() {
        assertEquals(Decision.Allow, decide("https://annas-archive.gl/md5/x", "https://partner.example.net/dl", gesture = true))
    }

    @Test
    fun `HTTP-Weiterleitung eines erlaubten Downloads ist erlaubt`() {
        assertEquals(Decision.Allow, decide("https://annas-archive.gl/slow_download/x", "https://cdn.example.net/f.epub", redirect = true))
    }

    @Test
    fun `direkte Navigation aus Adresszeile ist erlaubt`() {
        assertEquals(Decision.Allow, decide("https://a.example.org/", "https://b.example.net/", direct = true))
    }

    @Test
    fun `gleiche Website mit anderer Subdomain ist erlaubt`() {
        assertEquals(Decision.Allow, decide("https://www.example.org/a", "https://dl.example.org/b"))
        assertEquals(Decision.Allow, decide("https://a.example.co.uk/", "https://b.example.co.uk/"))
    }

    @Test
    fun `zweistufige Laendersuffixe zaehlen nicht als gleiche Website`() {
        assertEquals(Decision.Block("evil.co.uk"), decide("https://good.co.uk/", "https://evil.co.uk/"))
    }

    @Test
    fun `neuer Tab und Nicht-Web-Ursprung werden nicht eingeschraenkt`() {
        assertEquals(Decision.Allow, decide(null, "https://example.net/"))
        assertEquals(Decision.Allow, decide("about:blank", "https://example.net/"))
        assertEquals(Decision.Allow, decide("resource://android/assets/error/error.html", "https://example.net/"))
    }

    @Test
    fun `SiteKey`() {
        assertEquals("example.org", SiteKey.of("a.b.Example.ORG."))
        assertEquals("example.com.au", SiteKey.of("www.example.com.au"))
        assertEquals("192.0.2.1", SiteKey.of("192.0.2.1"))
        assertEquals("localhost", SiteKey.of("localhost"))
    }
}
