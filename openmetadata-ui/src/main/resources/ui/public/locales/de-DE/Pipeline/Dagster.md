# Dagster

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Dagster-Konnektors.

## Requirements

OpenMetadata ist mit Dagster bis Version <a href="https://docs.dagster.io/getting-started" target="_blank">1.0.13</a> integriert und funktioniert auch mit künftigen Dagster-Versionen weiter.

Das Ingestion-Framework verbindet sich über den <a href="https://docs.dagster.io/_apidocs/libraries/dagster-graphql#dagster_graphql.DagsterGraphQLClient" target="_blank">GraphQL-Python-Client von Dagster</a> mit der Dagster-Instanz und führt darüber die API-Aufrufe aus.

Weitere Informationen zum Dagster-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/pipeline/dagster" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host $(id="host")

URI für die Verwaltung des Pipeline-Dienstes. Geben Sie sie als URI-String im Format `scheme://hostname:port` an, z. B. `http://localhost:3000`.
$$

$$section
### Token $(id="token")

So verbinden Sie sich mit Dagster Cloud:
- Melden Sie sich bei Ihrem Dagster-Konto an.
- Klicken Sie in der oberen Navigationsleiste auf den Link `Settings`.
- Klicken Sie auf den Reiter `API Keys`.
- Klicken Sie auf die Schaltfläche `Create a New API Key`.
- Geben Sie Ihrem API-Schlüssel einen Namen und klicken Sie auf die Schaltfläche `Create API Key`.
- Kopieren Sie den erzeugten API-Schlüssel in die Zwischenablage und fügen Sie ihn in das Feld ein.
$$

$$section
### Timeout $(id="timeout")

Zeitlimit in Sekunden für die Verbindung zwischen OpenMetadata und der GraphQL-API von Dagster.

$$

$$section
### Strip Asset Key Prefix Length $(id="stripAssetKeyPrefixLength")

Anzahl der führenden Segmente, die aus den Pfaden der Asset Keys entfernt werden, bevor sie Tabellen zugeordnet werden.

**Zu den Asset Keys von Dagster:**

Asset Keys in Dagster sind pfadähnliche Bezeichner, dargestellt als Arrays von Strings (z. B. `["project", "environment", "schema", "table"]`). Beim Erfassen von Dagster-Pipelines versucht OpenMetadata, diese Asset Keys im Standardformat `database.schema.table` oder `schema.table` Tabellen-Entitäten zuzuordnen.

**Wann Sie diese Einstellung verwenden:**

Wenn Ihre Asset Keys über die Hierarchie Datenbank/Schema/Tabelle hinaus zusätzliche Präfix-Segmente enthalten, entfernen Sie diese Präfixe mit dieser Einstellung. Zum Beispiel:
- Asset Key: `["project", "environment", "schema", "table"]`
- Setzen Sie den Wert auf `2`, um `project` und `environment` zu entfernen
- Ergebnis: `schema.table` (passt zu den Tabellen-Entitäten in OpenMetadata)

Typische Anwendungsfälle sind das Entfernen von:
- Projekt- oder Arbeitsbereichskennungen
- Umgebungsnamen (dev/staging/prod)
- Präfixen von Storage-Buckets oder Containern

Der Standardwert ist `0` (es wird nichts entfernt).

$$
