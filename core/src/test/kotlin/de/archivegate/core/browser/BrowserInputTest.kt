package de.archivegate.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressInputTest {

    @Test
    fun `vollstaendige URLs bleiben erhalten`() {
        assertEquals("https://a.example/x?y=1", AddressInput.resolve(" https://a.example/x?y=1 ", "s.example"))
    }

    @Test
    fun `Domain ohne Schema bekommt https`() {
        assertEquals("https://a.example/faq", AddressInput.resolve("a.example/faq", null))
    }

    @Test
    fun `Onion ohne Schema bekommt http`() {
        val onion = "x".repeat(56) + ".onion"
        assertEquals("http://$onion/", AddressInput.resolve(onion, null))
    }

    @Test
    fun `Freitext wird zur Suche auf der bevorzugten Domain`() {
        assertEquals("https://s.example/search?q=der+zauberberg", AddressInput.resolve("der zauberberg", "s.example"))
        assertEquals("https://s.example/search?q=%C3%A4%26b", AddressInput.resolve("ä&b", "s.example"))
    }

    @Test
    fun `ohne bevorzugte Domain keine Suche`() {
        assertNull(AddressInput.resolve("thomas mann", null))
    }

    @Test
    fun `fremde Schemata werden verworfen`() {
        assertTrue(AddressInput.isAllowedScheme("https://a.example"))
        assertFalse(AddressInput.isAllowedScheme("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(AddressInput.isAllowedScheme("javascript:alert(1)"))
        assertFalse(AddressInput.isAllowedScheme("file:///sdcard/x"))
    }
}

class DownloadNamesTest {

    @Test
    fun `Content-Disposition mit UTF-8-Namen`() {
        val h = "attachment; filename=\"fallback.pdf\"; filename*=UTF-8''Der%20Zauberberg%20%E2%80%93%20Mann.epub"
        assertEquals("Der Zauberberg – Mann.epub", DownloadNames.parseContentDisposition(h))
    }

    @Test
    fun `einfacher Dateiname`() {
        assertEquals("buch.pdf", DownloadNames.parseContentDisposition("attachment; filename=\"buch.pdf\""))
        assertEquals("buch.pdf", DownloadNames.parseContentDisposition("attachment; filename=buch.pdf"))
    }

    @Test
    fun `Pfadangaben und Sonderzeichen werden entschaerft`() {
        assertEquals("passwd", DownloadNames.sanitize("../../etc/passwd"))
        assertEquals("a_b_c.pdf", DownloadNames.sanitize("a:b?c.pdf"))
        assertEquals("download", DownloadNames.sanitize("..."))
    }

    @Test
    fun `Fallback auf URL und MIME-Endung`() {
        assertEquals("abc123.epub", DownloadNames.fromResponse("https://x.example/get/abc123", null, "application/epub+zip") { "epub" })
        assertEquals("download", DownloadNames.fromResponse("https://x.example/", null, null))
    }

    @Test
    fun `ueberlange Namen werden mit Endung gekuerzt`() {
        val name = DownloadNames.sanitize("a".repeat(400) + ".pdf")
        assertTrue(name.endsWith(".pdf"))
        assertTrue(name.length <= 160)
    }
}
