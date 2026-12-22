# Grafana

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Grafana-Konnektors.

## Requirements

Um auf die Grafana-APIs zuzugreifen und Dashboards und Panels aus Grafana in OpenMetadata zu importieren, brauchen Sie passende Berechtigungen in Ihrer Grafana-Instanz.

- Authentifizieren Sie sich mit einem Service Account Token (das Token beginnt in der Regel mit `glsa_`).
- Das Token muss ausreichende Berechtigungen haben, um Dashboards, Ordner und Datenquellen zu lesen. Für eine vollständige Abdeckung wird die Rolle „Admin“ empfohlen.

Weitere Informationen zum Grafana-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/grafana" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

Die Basis-URL Ihrer Grafana-Instanz.

**Beispiele:**
- Grafana Cloud: `https://<your-org>.grafana.net`
- Selbst gehostet: `https://grafana.company.com`
- Lokale Entwicklung: `http://localhost:3000`

Wenn Sie die Erfassung von OpenMetadata in Docker ausführen und Ihre Grafana-Instanz unter `localhost` läuft, verwenden Sie `host.docker.internal` als Hostnamen.
$$

$$section
### Service Account Token $(id="apiKey")

Service Account Token für die Authentifizierung bei den Grafana-APIs.

- Verwenden Sie bevorzugt Service Account Tokens (Format wie `glsa_xxxxx`).
- Ältere API-Schlüssel (Legacy API Keys) unterstützt Grafana seit Januar 2025 nicht mehr.
- Unterstützt werden sowohl selbst gehostete Instanzen als auch Grafana Cloud.
- Für eine vollständige Erfassung der Metadaten wird die Rolle „Admin“ empfohlen.
$$

$$section
### Verify SSL $(id="verifySSL")

Aktiviert oder deaktiviert die Prüfung des SSL-Zertifikats bei der Verbindung zu Grafana.

- Standard: `true`
- Nur für Entwicklung und Tests deaktivieren.
$$

$$section
### Page Size $(id="pageSize")

Seitengröße für paginierte Anfragen an die Grafana-API.

- Standard: `100`
- Erhöhen Sie den Wert, wenn Sie viele Dashboards haben und weniger API-Aufrufe wünschen.
$$
