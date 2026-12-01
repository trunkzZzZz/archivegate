# ArchiveGate

Android-App, die die **offiziellen Domains von Anna's Archive** findet und prüft und sie in einem
**datenschutzfreundlichen Browser** öffnet – auch dann, wenn Provider die Seite per DNS-Sperre (CUII)
oder tiefer blockieren.

- **Domain-Finder:** Domains aus Wikidata, Wikipedia und der offiziellen Mirror-Liste. Eine Domain gilt
  erst als bestätigt, wenn mindestens zwei unabhängige Quellen sie nennen. Die App prüft Erreichbarkeit,
  TLS und einen Inhalts-Fingerabdruck und erkennt Sperrseiten. Als Betrug gemeldete Domains werden
  markiert.
- **Browser:** GeckoView (Firefox-Engine) mit privaten Tabs, Downloads in einen selbst gewählten Ordner,
  Lesezeichen und einem Werbe- und Trackerblocker (uBlock Origin).
- **Drei Netzwerkstufen:**
  - **DNS-over-HTTPS:** schnell, reicht gegen DNS-Sperren
  - **Tor:** optional mit obfs4- oder Snowflake-Bridges
  - **WireGuard:** eigener VPN-Zugang, Split-Tunnel nur für die App
- **Automatischer Wechsel:** Bei erkannter Sperre steigt die App selbst auf die nächste Stufe um.
- **Kill-Switch:** Fällt Tor oder WireGuard aus, geht nichts mehr ungeschützt hinaus.

> **Kurzanleitung Bauen:** Kontakt-URL eintragen (siehe [Kontakt-URL](#kontakt-url-pflicht)), dann
> `./gradlew :app:assembleDebug`. Release-Build und Signieren: [docs/BUILD.md](docs/BUILD.md).

---

## Architektur

```mermaid
flowchart TB
    subgraph UI["UI (Jetpack Compose)"]
        Domains[Domains]
        Browser[Browser + Statuszeile]
        Downloads[Downloads]
        Bookmarks[Lesezeichen]
        Settings[Optionen]
    end

    subgraph App[":app – Android"]
        Repo[DomainRepository<br/>+ Room-Cache]
        Worker[DomainRefreshWorker<br/>WorkManager]
        Net[NetworkController<br/>Stufenwahl, Kill-Switch]
        Clients[NetworkClientsProvider<br/>OkHttp je Stufe]
        Tabs[TabManager<br/>GeckoSessions]
        Tor[TorController<br/>tor-android + IPtProxy]
        WG[WireGuardManager<br/>GoBackend / VpnService]
        DL[DownloadController<br/>SAF]
    end

    subgraph Gecko["GeckoView-Runtime (TRR-Modus 3 = nur DoH)"]
        Gate[Gate-Erweiterung<br/>Proxy-Routing, Kill-Switch, WebRTC aus]
        UBO[uBlock Origin<br/>Filterlisten]
    end

    subgraph Core[":core – reines Kotlin/JVM, unit-getestet"]
        Finder[DomainFinder<br/>Quellen, Konsens, Prober]
        Block[BlockDetector]
        Policy[TierFallbackPolicy]
        Guard[NavigationGuard]
        TorCfg[TorrcBuilder / Bridges]
    end

    Domains --> Repo
    Worker --> Repo
    Repo --> Finder
    Repo --> Clients
    Browser --> Tabs
    Tabs --> Gate
    Tabs --> UBO
    Tabs --> Guard
    Tabs -- Ladefehler --> Net
    Net --> Policy
    Net --> Tor
    Net --> WG
    Net -- Route --> Gate
    Net --> Clients
    Tor --> TorCfg
    Finder --> Block
    Tabs --> DL
```

### Module

| Modul | Inhalt |
|---|---|
| `:core` | Plattformunabhängige Logik ohne Android-Abhängigkeit, vollständig per JUnit/MockWebServer getestet: Quellen-Parser, Konsens, Prober, Sperrerkennung, Stufen-Policy, torrc/Bridges, WireGuard-Konfiguration, Redirect-Blocker, Eingabeprüfung. |
| `:app` | Android-Schicht: Hilt-DI, Room, DataStore, WorkManager, GeckoView, Tor, WireGuard, Compose-UI. |

### Domain-Finder (Modul 1)

1. **Phase 1, unabhängige Quellen:**
   - Wikidata (`P856`, offizielle Website)
   - Infobox der englischen Wikipedia
2. **Konsens:** Eine Domain gilt als **bestätigt**, wenn mindestens zwei Quellen sie nennen. Funde aus nur
   einer Quelle bleiben **unbestätigt** und werden mit Warnhinweis angezeigt.
3. **Phase 2, offizielle Mirror-Liste:** Sie wird ausschließlich von einer bereits bestätigten Domain
   geladen, die den Fingerabdruck-Test besteht. So kann eine gefälschte Seite keine Liste unterschieben.
   Die Liste liefert weitere Domains und eine Liste bekannter Betrugsdomains („DO NOT USE“).
4. **Prüfung jeder Domain:** DNS über DoH und zum Vergleich über den Provider-DNS (Sperrerkennung),
   TLS, HTTP-Status, Latenz und Inhalts-Fingerabdruck.
5. **Ergebnis:** Speicherung in Room; ein WorkManager-Job aktualisiert periodisch (Standard 24 h).
   Fällt eine Quelle vorübergehend aus, bleibt eine frühere Bestätigung erhalten (`TrustCarryOver`).

Auch eine selbst eingetragene **Onion-Adresse** durchläuft diese Prüfung. Bei aktivem Tor wird sie als
Startseite bevorzugt.

### Browser (Modul 2)

- **GeckoView 161** im TRR-Modus 3: DNS läuft nur über DoH, ohne Rückfall auf den Provider-DNS.
- **Datenschutz-Voreinstellungen:**
  - strikter Tracking-Schutz, Safe Browsing aus
  - private Tabs als Standard; Websitedaten werden beim Beenden gelöscht
- **Schema-Filter:** `intent:`, `mailto:`, `file:` usw. werden nie an andere Apps oder das Dateisystem
  weitergereicht.
- **Downloads:** über das Storage Access Framework in einen selbst gewählten Ordner, als
  Vordergrunddienst.

### Netzwerkstufen und Kill-Switch (Modul 3)

| Stufe | Wie | Gegen |
|---|---|---|
| DoH | Browser: Gecko-TRR; App: OkHttp mit `DnsOverHttps` | DNS-Sperren (CUII) |
| Tor | tor-android im App-Prozess, Browser über SOCKS (`proxyDNS`), Bridges über IPtProxy (obfs4/Snowflake, eingebaute Bridges per Moat vom Tor Project) | IP-/SNI-Sperren, Überwachung |
| WireGuard | offizielle WireGuard-Bibliothek, `VpnService` mit Split-Tunnel nur für ArchiveGate | wie Tor, mit eigenem VPN-Anbieter |

**Routing des Browsers:**
- Die eingebaute Gate-Erweiterung (`assets/extensions/gate`) setzt für jede Anfrage die Route, die der
  `NetworkController` vorgibt: direkt, SOCKS oder Block.
- Sie ist **fail-closed**: Bis die App eine Route geschickt hat, ist alles gesperrt.

**Kill-Switch:**
- **Auslöser:** Tor oder WireGuard ist nicht bereit oder fällt aus. WireGuard gilt erst als bereit, wenn der Server per Handshake geantwortet hat (sonst nach 15 s Kill-Switch). Im Betrieb gilt der Server als weg, wenn die App sendet, aber seit über 195 s kein Handshake mehr kam (`WgHealth`).
- **Browser:**
  - Seitenaufrufe blockiert `webRequest`.
  - Anfragen anderer Erweiterungen (z. B. uBlock-Listen-Updates) sieht `webRequest` nicht. Sie laufen
    deshalb über einen absichtlich toten Proxy (`127.0.0.1:9`) und scheitern. Gecko weicht in dem Fall
    nicht auf eine Direktverbindung aus; das ist auf dem Gerät geprüft.
- **App-eigene Verbindungen:** verweigern jede Anfrage.
- **Unter Tor:** Die App löst keine Namen lokal auf; das wäre ein DNS-Leck am Tunnel vorbei.
- **WebRTC:** ist abgeschaltet, sonst könnte es die echte IP per UDP am Proxy vorbei verraten.

**Automatischer Wechsel (`TierFallbackPolicy`):**
- **Richtung:** nur nach oben (DoH → Tor → WireGuard), nie zurück auf eine ungeschütztere Stufe.
- **Auslöser:** nur Fehler bei bekannten Archiv-Domains – ein Tippfehler startet nicht Tor.
- **Kein Wechsel bei TLS-Fehlern:** Ein Zertifikatsfehler ist kein Sperrsignal, sondern ein Warnsignal.

**Technischer Hinweis zu Tor:** Tor lässt sich im selben Prozess nicht sicher stoppen und neu starten;
der Versuch endete auf dem Gerät mit einem Absturz in `libtor`. Tor startet deshalb einmal pro Prozess.
Danach wird es nur noch pausiert (`DisableNetwork`) oder per `SETCONF` umkonfiguriert, wie im Tor
Browser.

### Werbe- und Trackerblocker (Modul 4)

- **uBlock Origin** als eingebaute Erweiterung, auch in privaten Tabs aktiv. Aktive Listen:
  - EasyList, EasyPrivacy
  - uBO-eigene Listen
  - Peter Lowe's
  - EasyList Germany
  - die eigene Liste `app/blocker/fake-download-buttons.txt`
- **Eigene Liste:** blendet Köder-Buttons aus, die auf bekannte Popunder- und Werbenetze verlinken, und
  blockiert deren Pop-ups.
- **Bedienung:**
  - Zähler blockierter Anfragen in der Statuszeile
  - uBO-Popup mit Ausnahme pro Website
  - Dashboard für Listen und Ausnahmen
- **Redirect-Blocker (`NavigationGuard`):** Skript- oder Meta-Umleitungen auf fremde Websites ohne Klick
  des Nutzers werden verhindert; eine Snackbar bietet „Öffnen“ an. HTTP-Weiterleitungen von
  Download-Servern bleiben erlaubt.
- **Pop-ups ohne Nutzergeste:** werden blockiert, ebenfalls mit „Öffnen“-Snackbar.
- **Filter-Updates:** übernimmt uBlock Origin selbst, alle paar Tage, solange die App läuft. Die Updates
  laufen über die aktive Netzwerkstufe und unterliegen dem Kill-Switch. Ein separater WorkManager-Job
  ist nicht möglich, weil uBO nur im laufenden Browser existiert und sich von außen nicht steuern lässt.

**Woher uBO kommt:** uBO-Code liegt **nicht** im Repository. Der Gradle-Task `prepareUblock` lädt das
offizielle Release von GitHub, prüft die SHA-256-Prüfsumme und patcht nur die Listen-Registry
`assets/assets.json`:
- EasyList Germany ist immer aktiv.
- Die eigene Liste ist eingetragen.
- Die Registry selbst wird nicht aus dem Netz ersetzt.

Versionswechsel: `ublockVersion` und `ublockSha256` in `app/build.gradle.kts` anpassen.

### Einstellungen

In den Optionen lassen sich einstellen:
- Netzwerkstufe, Automatik, Bridges, WireGuard-Profile (über das Netzwerk-Panel)
- DoH-Anbieter: Cloudflare, Quad9, Mullvad oder eine eigene https-Adresse
- Prüfintervall der Domains, Onion-Adresse
- privater Modus
- Daten löschen: Cache, Cookies/Websitedaten, Verlauf
- Werbeblocker an/aus, Filterlisten

---

## Bauen

Voraussetzungen:
- Android Studio (aktuell) bzw. **JDK 17+**
- Android SDK mit **Platform 37.2**
- Internet beim ersten Build (Gradle-Abhängigkeiten, GeckoView vom Mozilla-Maven, uBlock-Origin-Release)

```bash
./gradlew :app:assembleDebug          # Debug-APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew :core:test :app:testDebugUnitTest   # Unit-Tests
```

- **Debug-Build:** läuft als eigene App `de.archivegate.debug` („ArchiveGate Debug“) neben dem
  Release-Build.
- **Unterstützte Architektur:** nur arm64-v8a; GeckoView bringt rund 80 MB native Bibliotheken pro ABI mit.

**Release-Build und Signieren:** siehe **[docs/BUILD.md](docs/BUILD.md)**.

### Kontakt-URL (Pflicht)

Wikidata und Wikipedia blockieren automatisierte Anfragen ohne Kontaktangabe im User-Agent mit
**HTTP 403** ([Wikimedia User-Agent Policy](https://meta.wikimedia.org/wiki/User-Agent_policy)). Ohne
Kontakt-URL findet der Domain-Finder deshalb nichts; die App zeigt dann im Domains-Tab einen Hinweis.

Eintragen in `local.properties` (nicht eingecheckt) oder `~/.gradle/gradle.properties`:

```properties
archivegate.contactUrl=https://example.org/archivegate
```

Erlaubt ist nur eine https-URL, etwa die Projektseite oder ein Issue-Tracker. Sie landet zur Build-Zeit
in `BuildConfig.CONTACT_URL` und wird als `ArchiveGate/<version> (+<url>)` gesendet. Steht keine
eigene Website zur Verfügung, genügt auch eine öffentliche Repository-Seite.

---

## Tests

**Unit-Tests:** 119, über `:core` und `:app`.

| Bereich | Tests |
|---|---|
| Domain-Verifizierung | `DomainConsensusTest`, `ParsersTest` (gegen echte, gespeicherte Antworten), `ProbeTests`, `DomainFinderTest`, `TrustCarryOverTest`, `DomainRepositoryTest` |
| Sperrerkennung | `BlockDetectorTest` |
| Netzwerk | `NetworkTierTest` (Fallback-Policy, torrc, Bridges, Laufzeit-Umkonfiguration), `WgConfigTextTest`, `WgHealthTest`, `NetworkControllerTest` (Kill-Switch, Stufenwechsel) |
| Browser | `BrowserInputTest`, `NavigationGuardTest`, `SettingsInputTest` |

**Auf einem echten Gerät getestet** (Xiaomi, Android 16, arm64):
- **Netzwerk:**
  - DoH
  - Tor ohne Bridges, mit obfs4 und mit Snowflake, inklusive Wechsel zur Laufzeit
  - Kill-Switch, auch für uBO-Updates
  - automatischer Wechsel bei DNS-Sperre
  - WebRTC-Sperre
- **Browser:**
  - uBO mit Zähler, Website-Ausnahme und Dashboard
  - Downloads, Lesezeichen, Tabs
- **Release-Build:** mit R8, signiert.

Auch WireGuard ist mit einem echten Profil (Proton VPN Free) getestet: Import, VPN-Erlaubnis, Split-Tunnel nur für ArchiveGate, Ausgang über den Tunnel, Abbau beim Stufenwechsel.

---

## Grenzen

- **Captchas:** Über Tor zeigt Anna's Archive häufig eine DDoS-Guard-Prüfung. Die App löst Captchas
  bewusst nicht automatisch. Eine Onion-Adresse umgeht das Problem.
- **Kein Ersatz für Tor Browser:** Gegen gezielte Angreifer schützt der Tor Browser mit seinem
  Fingerprinting-Schutz besser. ArchiveGate zielt auf Provider-Sperren und alltägliche Privatsphäre.
- **Bridges:** Moat liefert die eingebauten Bridges des Tor Project. In stark zensierten Netzen helfen
  eigene Bridges von [bridges.torproject.org](https://bridges.torproject.org).

## Lizenzen

ArchiveGate bündelt bzw. lädt beim Build:

| Komponente | Lizenz |
|---|---|
| [uBlock Origin](https://github.com/gorhill/uBlock) | **GPL-3.0** |
| [GeckoView](https://mozilla.github.io/geckoview/) | MPL-2.0 |
| [tor-android](https://github.com/guardianproject/tor-android) / Tor | BSD-3-Clause |
| [IPtProxy](https://github.com/tladesignz/IPtProxy) (obfs4/Snowflake) | MIT (Lyrebird/Snowflake: BSD) |
| [WireGuard Android](https://git.zx2c4.com/wireguard-android/) | Apache-2.0 (Tunnel-Bibliothek) |
| ZXing Android Embedded | Apache-2.0 |
| Filterlisten (EasyList & Co.) | jeweilige Listenlizenzen (GPL-3.0 / CC BY-SA 3.0) |

**Hinweis zur GPL:** uBlock Origin ist GPL-3.0. Wer eine APK weitergibt, muss den Quellcode von uBO
zugänglich machen. Das geschieht durch den Verweis auf das unveränderte offizielle Release, dessen
Version und Prüfsumme in `app/build.gradle.kts` stehen, und auf die dokumentierten Datenänderungen im
Task `prepareUblock`. Wer die APK öffentlich verteilt, legt am besten diese README oder einen
entsprechenden Hinweis bei.
