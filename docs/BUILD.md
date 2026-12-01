# Release-APK bauen und signieren

Diese Anleitung erzeugt eine **signierte Release-APK** zum Installieren per Sideload (ohne Play Store).
Jeder Schritt wurde mit einem Test-Schlüssel durchgespielt und die APK auf einem Gerät geprüft.

## Voraussetzungen

- **JDK 17 oder neuer:** `keytool` gehört zum JDK; Android Studio bringt ein passendes JBR mit.
- **Android SDK** mit Platform 37.2 und den Build-Tools; `apksigner` liegt unter
  `<sdk>/build-tools/<version>/`.
- **Kontakt-URL** in `local.properties`, siehe README, Abschnitt „Kontakt-URL“. Ohne sie findet die
  Release-App keine Domains.
- **Internet beim ersten Build:** Gradle lädt uBlock Origin und prüft die SHA-256-Prüfsumme.

## 1. Signierschlüssel einmalig erzeugen

```bash
keytool -genkeypair -v \
  -keystore archivegate-release.jks \
  -alias archivegate \
  -keyalg RSA -keysize 4096 \
  -validity 10000 \
  -dname "CN=ArchiveGate"
```

`keytool` fragt nach einem Passwort. Nimm ein langes, zufälliges und bewahre es im Passwortmanager auf.

> ⚠️ **Den Schlüssel sicher aufbewahren und sichern.**
> - Updates installieren sich nur, wenn sie mit **demselben** Schlüssel signiert sind. Geht der Schlüssel
>   verloren, müssen alle Nutzer die App deinstallieren und neu installieren; dabei gehen ihre Daten
>   verloren.
> - Wer den Schlüssel hat, kann Updates unterschieben.
> - Den Schlüssel nie ins Repository legen. `*.jks`, `*.keystore` und `keystore.properties` stehen
>   bereits in `.gitignore`.
> - Speicherort: außerhalb des Projektordners, z. B. `~/keys/`, und mit einer verschlüsselten
>   Sicherungskopie.

## 2. Gradle den Schlüssel bekanntgeben

**Variante A – lokale Datei** `keystore.properties` im Projektwurzelordner (nicht eingecheckt):

```properties
storeFile=/home/<du>/keys/archivegate-release.jks
storePassword=<Keystore-Passwort>
keyAlias=archivegate
keyPassword=<Schlüssel-Passwort>
```

Unter Windows Pfade mit `/` oder `\\` schreiben, z. B. `C:/Users/<du>/keys/archivegate-release.jks`.

**Variante B – Umgebungsvariablen** (CI, ohne Datei auf der Platte):

```bash
export ARCHIVEGATE_KEYSTORE=/pfad/zu/archivegate-release.jks
export ARCHIVEGATE_KEYSTORE_PASSWORD=...
export ARCHIVEGATE_KEY_ALIAS=archivegate
export ARCHIVEGATE_KEY_PASSWORD=...
```

So verhält sich der Build:
- Existiert `keystore.properties`, hat die Datei Vorrang.
- Fehlt darin ein Eintrag, bricht der Build mit einer klaren Meldung ab.
- Fehlen Datei **und** Variablen, entsteht eine unsignierte Release-APK, die sich nicht installieren
  lässt.

## 3. Version erhöhen (bei jedem Update)

In `app/build.gradle.kts`:

```kotlin
versionCode = 2        // muss bei jedem Release steigen, sonst lehnt Android das Update ab
versionName = "0.2.0"
```

## 4. Bauen

```bash
./gradlew clean :core:test :app:testDebugUnitTest :app:assembleRelease
```

Ergebnis: `app/build/outputs/apk/release/app-release.apk`, etwa 118 MB, nur arm64. Der Build dauert
einige Minuten, weil R8 optimiert.

Signiert wird mit **APK Signature Scheme v2 und v3**. v1 (JAR) ist abgeschaltet; ab Android 7 ist es
nicht nötig, und die App braucht ohnehin Android 8.

## 5. Signatur prüfen

```bash
<sdk>/build-tools/<version>/apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
```

Erwartete Ausgabe (Auszug):

```
Verifies
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
Signer #1 certificate SHA-256 digest: <Fingerabdruck>
```

Den **SHA-256-Fingerabdruck** mit der APK zusammen veröffentlichen. Damit können Nutzer prüfen, dass
eine heruntergeladene APK wirklich von dir stammt, z. B. mit der App „AppVerifier“ oder mit
`apksigner`.

## 6. Installieren

**Per USB/ADB:**

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

**Ohne Computer:** Die APK aufs Gerät kopieren, im Dateimanager antippen und einmalig die Installation
aus dieser Quelle erlauben.

Hinweise:
- Debug- und Release-App sind getrennte Apps (`de.archivegate.debug` bzw. `de.archivegate`) und können
  gleichzeitig installiert sein.
- `INSTALL_FAILED_UPDATE_INCOMPATIBLE` bedeutet: Es ist bereits eine Version mit **anderem** Schlüssel
  installiert. Sie muss zuerst deinstalliert werden; ihre Daten gehen dabei verloren.

## 7. Nach dem Installieren kurz prüfen

1. **Domains-Tab:** Domains erscheinen mit „bestätigt“. Ein roter Hinweis auf HTTP 403 bedeutet, dass
   die Kontakt-URL fehlt.
2. **Browser:** Eine Seite laden; das grüne Schild in der Statuszeile zählt blockierte Anfragen.
3. **Netzwerk-Panel:** Auf Tor umschalten (Statuszeile antippen). https://check.torproject.org meldet
   „Congratulations“.

## Weitergabe und Lizenz

Die APK enthält uBlock Origin (GPL-3.0). Bei der Weitergabe auf den Quellcode verweisen; Details stehen
in der README, Abschnitt „Lizenzen“.

## Fehlerbehebung

| Problem | Ursache / Lösung |
|---|---|
| `uBlock-Origin-Download: SHA-256 stimmt nicht` | Download beschädigt oder manipuliert. Erneut bauen. Tritt es wieder auf, nicht die Prüfsumme anpassen, sondern das Release auf GitHub prüfen. |
| `keystore.properties unvollständig, es fehlt: …` | Fehlenden Eintrag ergänzen. |
| `Keystore was tampered with, or password was incorrect` | Falsches `storePassword`. |
| uBlock Origin fehlt in der App | Build nicht über Gradle erzeugt, oder `ignoreAssetsPattern` geändert. Der Ordner `_locales` muss mit ins APK. |
| Domains-Tab bleibt leer, Hinweis auf HTTP 403 | Kontakt-URL fehlt; in `local.properties` eintragen und neu bauen. |
