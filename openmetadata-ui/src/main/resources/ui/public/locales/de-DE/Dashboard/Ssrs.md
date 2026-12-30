# SSRS

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors für SQL Server Reporting Services (SSRS).

## Requirements

Um auf die SSRS REST API zuzugreifen und Berichte aus SQL Server Reporting Services in OpenMetadata zu importieren, brauchen Sie ein Dienstkonto mit passenden Berechtigungen auf Ihrer SSRS-Instanz.

- Der Benutzer braucht im SSRS-Portal mindestens die Rolle **Browser**, um Berichte und Ordner aufzulisten.
- Für das vollständige Auslesen der Metadaten einschließlich der Datenquellen wird die Rolle **Content Manager** empfohlen.
- Auf dem Berichtsserver muss die SSRS REST API v2.0 aktiviert sein (verfügbar ab SSRS 2017).

Weitere Informationen zum SSRS-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/ssrs" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

Die Basis-URL Ihrer SSRS-Report-Server-Instanz.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu SSRS. Das sollte ein Windows-Domänenkonto oder ein lokales Konto mit ausreichenden Berechtigungen auf dem Berichtsserver sein.

**Format:** `DOMAIN\username` für Domänenkonten oder nur `username` für lokale Konten.
$$

$$section
### Password $(id="password")

Passwort des Benutzerkontos für die Verbindung zu SSRS.
$$

$$section
### Verify SSL $(id="verifySSL")

Aktiviert oder deaktiviert die Prüfung des SSL-Zertifikats bei der Verbindung zu SSRS.

Mögliche Werte:
- `validate`: Das Zertifikat wird mit dem öffentlichen Zertifikat geprüft (für den Produktivbetrieb empfohlen).
- `ignore`: Die Zertifikatsprüfung wird übersprungen (nur für Entwicklung und Tests verwenden).
- `no-ssl`: Keine SSL-Prüfung nötig (Standard, für HTTP-Verbindungen).
$$

$$section
### SSL Config $(id="sslConfig")

Client-SSL-Konfiguration, falls Sie sich mit einer SSRS-Instanz mit aktiviertem SSL verbinden.
$$

$$section
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung.
$$

$$section
### SSL Certificate $(id="sslCertificate")
Das SSL-Zertifikat für die Client-Authentifizierung.
$$

$$section
### SSL Key $(id="sslKey")
Der private Schlüssel zum SSL-Zertifikat.
$$
