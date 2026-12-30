# Exasol

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Exasol-Konnektors.

## Requirements

* Exasol >= 7.1

Weitere Informationen zum Exasol-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/exasol" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Connection Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Exasol. Der Benutzer sollte berechtigt sein, alle Metadaten in Exasol zu lesen.
$$

$$section
### Password $(id="password")

Passwort des Benutzers, der sich mit Exasol verbindet.
$$

$$section
### Host and Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Exasol-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:8563` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:8563` als Wert.
$$

$$section
### SSL/TLS Settings $(id="tls")
Modus bzw. Einstellung für die SSL-Validierung:

#### validate-certificate (**Standard**)
Verwendet Transport Layer Security (TLS) und prüft das Serverzertifikat anhand der Zertifikatsspeicher des Systems.

#### ignore-certificate
Verwendet Transport Layer Security (TLS), prüft das Serverzertifikat aber nicht. Das sollte nicht in der Produktion verwendet werden. Beim Testen mit selbstsignierten Zertifikaten kann es nützlich sein.

#### disable-tls
Verwendet kein Transport Layer Security (TLS). Die Daten werden im Klartext übertragen (ohne Verschlüsselung).
Das kann in seltenen Fällen bei der Fehlersuche helfen, verwenden Sie es aber nicht in der Produktion.
$$

