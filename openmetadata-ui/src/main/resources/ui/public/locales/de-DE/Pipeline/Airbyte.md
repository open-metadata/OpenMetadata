# Airbyte

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Airbyte-Konnektors. Die vollständige Dokumentation zu Airbyte finden Sie <a href="https://docs.open-metadata.org/connectors/pipeline/airbyte" target="_blank">hier</a>.

## Requirements

Die Metadaten von Airbyte werden über die <a href="https://docs.airbyte.com/api-documentation/" target="_blank">API</a> ausgelesen. Für diese Erfassung brauchen Sie nur einen Benutzer mit Berechtigungen für die Airbyte-Instanz.

Weitere Informationen zum Airbyte-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/pipeline/airbyte" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")
Geben Sie den vollständigen Endpunkt des Dienstes als URI im Format scheme://hostname:port ein.
Beispiele:
- Lokal: http://localhost:8000
- Docker: http://host.docker.internal:8000
- Airbyte Cloud: https://api.airbyte.com
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Airbyte.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu Airbyte.
$$

$$section
### Client ID $(id="clientId")
Client-ID der in Airbyte registrierten Anwendung.
$$

$$section
### Client Secret $(id="clientSecret")
Client Secret der in Airbyte registrierten Anwendung.
$$

$$section
### Api Version $(id="apiVersion")

Die Version der Airbyte REST API, die verwendet werden soll. Standardwert ist `api/v1`.
Für Airbyte Cloud können Sie einfach `v1` verwenden.
$$